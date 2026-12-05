package com.seminar.mentalhealth.service;

import dev.langchain4j.data.document.Document;
import dev.langchain4j.data.document.DocumentSplitter;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.document.splitter.DocumentSplitters;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.filter.MetadataFilterBuilder;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;


@Slf4j
@Service
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE)
public class DocumentIngestionService {

    // Dòng tiêu đề Markdown: 1-6 dấu '#', khoảng trắng, rồi nội dung tiêu đề.
    // group(1) = chuỗi '#' (dùng để biết cấp), group(2) = chữ tiêu đề.
    static final Pattern HEADING = Pattern.compile("^(#{1,6})\\s+(.+?)\\s*$");

    // Kích thước chunk tối đa và phần chồng lấp, tính theo KÝ TỰ (không phải token).
    static final int MAX_CHARS = 1200;
    static final int OVERLAP_CHARS = 150;

    final EmbeddingModel embeddingModel;
    final EmbeddingStore<TextSegment> embeddingStore;

    @Value("${rag.pipeline.path:../rag_pipeline}")
    String ragPipelinePath;

    // Một mục của tài liệu
    private record Section(String heading, String body) {}

    // Đổi tên file gốc (.pdf/.html) sang tên file đã làm sạch (.md) do clean_data.py tạo ra.
    private static String processedName(String rawFileName) {
        int dot = rawFileName.lastIndexOf('.');
        return (dot > 0 ? rawFileName.substring(0, dot) : rawFileName) + ".md";
    }

    /**
     * Điểm vào chính: nạp tất cả tài liệu được liệt kê trong metadata.csv.
     * Chạy lại nhiều lần an toàn, vì vector cũ của mỗi source_id bị xóa trước khi nạp lại.
     */
    public void ingestProcessedDocuments() throws IOException {
        Path base = Paths.get(ragPipelinePath).toAbsolutePath().normalize();
        Path processedDir = base.resolve("processed_documents");

        // Đọc toàn bộ metadata.csv thành danh sách các dòng (mỗi dòng là Map cột -> giá trị).
        List<Map<String, String>> rows =
                loadMetadata(base.resolve("raw_documents").resolve("metadata.csv"));

        int ok = 0;
        for (Map<String, String> row : rows) {
            String fileName = row.getOrDefault("file_name", "");
            if (fileName.isBlank()) {
                // Dòng ghi trước (chưa tải file) thì bỏ qua, không báo lỗi.
                log.warn("Bỏ qua dòng metadata thiếu file_name: {}", row.get("source_id"));
                continue;
            }
            // Kểm tra sự tồn tại của file .md tương ứng trong thư mục processed_documents
            Path processed = processedDir.resolve(processedName(fileName));
            if (!Files.exists(processed)) {
                log.warn("Chưa có file đã xử lý cho {}: {}", row.get("source_id"), processed);
                continue;
            }
            ingestFile(processed, row);
            ok++;
        }
        log.info("Hoàn tất nạp {}/{} tài liệu.", ok, rows.size());
    }

    // Nạp một tài liệu: chunk, xóa vector cũ, embed rồi lưu.
    private void ingestFile(Path processedFile, Map<String, String> meta) throws IOException {
        String sourceId = meta.get("source_id");
        String text = Files.readString(processedFile, StandardCharsets.UTF_8);

        // Cắt văn bản thành danh sách các TextSegment kèm đầy đủ metadata
        List<TextSegment> segments = buildSegments(text, meta);
        if (segments.isEmpty()) {
            log.warn("Không tạo được chunk nào cho {}", sourceId);
            return;
        }

        // Xóa chunk cũ của tài liệu này để chạy lại không bị nhân đôi.
        removeExisting(sourceId);

        // Embed toàn bộ chunk một lượt, rồi lưu cặp (vector, chunk).
        embeddingStore.addAll(embeddingModel.embedAll(segments).content(), segments);
        log.info("Đã nạp {} chunk cho {}", segments.size(), sourceId);
    }

    // Xóa toàn bộ các vector đã tồn tại trong EmbeddingStore thuộc về sourceId đang xử lý
    private void removeExisting(String sourceId) {
        try {
            embeddingStore.removeAll(MetadataFilterBuilder.metadataKey("source_id").isEqualTo(sourceId));
        } catch (UnsupportedOperationException e) {
            log.warn("EmbeddingStore không hỗ trợ xóa theo filter; có thể bị trùng vector cho {}", sourceId);
        }
    }

    /**
     * Chiến lược phân mảnh lai (Hybrid Chunking):
     * Bước 1: Tách tài liệu theo cấu trúc đề mục Markdown (splitIntoSections).
     * Bước 2: Dùng Recursive Splitter chia nhỏ các section dài quá MAX_CHARS (1200 ký tự).
     * Bước 3: Chèn tiền tố ngữ cảnh "[Tiêu đề tài liệu > Mục con]" và mã định danh chunk_id vào từng đoạn.
     */
    private List<TextSegment> buildSegments(String text, Map<String, String> meta) {
        DocumentSplitter splitter = DocumentSplitters.recursive(MAX_CHARS, OVERLAP_CHARS);
        String sourceId = meta.get("source_id");
        String title = meta.getOrDefault("title", "");

        List<TextSegment> out = new ArrayList<>();
        int counter = 0;  // đánh số chunk liên tục trong cùng tài liệu

        for (Section section : splitIntoSections(text)) {
            if (section.body().isBlank()) continue;  // mục chỉ có tiêu đề, không có nội dung

            // Sao chép toàn bộ siêu dữ liệu từ metadata.csv và bổ sung tên mục (section)
            Metadata md = new Metadata();
            meta.forEach((k, v) -> md.put(k, v == null ? "" : v));
            md.put("section", section.heading());

            // Tạo nhãn ngữ cảnh đầu đoạn (Contextual Header) giúp LLM hiểu đoạn văn thuộc phần nào trong tài liệu
            String prefix = "[" + title
                    + (section.heading().isEmpty() ? "" : " > " + section.heading()) + "]\n";

            // Cắt mục thành các chunk <= MAX_CHARS (thử theo đoạn, câu, rồi từ).
            // Mục ngắn hơn ngưỡng thì giữ nguyên thành một chunk.
            for (TextSegment part : splitter.split(Document.from(section.body(), md))) {
                Metadata m = part.metadata().copy();
                m.put("chunk_id", sourceId + "_" + String.format("%03d", counter++));
                out.add(TextSegment.from(prefix + part.text(), m));
            }
        }
        return out;
    }

    /**
     * Phân tích cấu trúc cây tiêu đề Markdown (# đến ######).
     * Duy trì mảng path[6] để ghép chuỗi đường dẫn phân cấp (vd: "Chương 1 > Kỹ thuật thở > Các bước thực hiện"),
     * đảm bảo các đoạn văn bản không bị tách rời khỏi ngữ cảnh đề mục cha.
     */
    private List<Section> splitIntoSections(String text) {
        List<Section> sections = new ArrayList<>();
        String[] path = new String[6];
        String heading = "";
        StringBuilder buf = new StringBuilder();

        for (String line : text.split("\n", -1)) {
            Matcher m = HEADING.matcher(line);
            if (m.matches()) {
                // Lưu lại nội dung của section trước đó khi gặp một tiêu đề mới
                sections.add(new Section(heading, buf.toString().trim()));
                buf.setLength(0);

                // Cập nhật cấp độ tiêu đề hiện tại và xóa các tiêu đề cấp con cũ bên dưới nó
                int level = m.group(1).length();
                path[level - 1] = m.group(2).trim();
                for (int i = level; i < path.length; i++) path[i] = null;

                // Ghép các cấp còn lại thành chuỗi "Cấp 1 > Cấp 2 > ...".
                heading = Arrays.stream(path).filter(Objects::nonNull)
                        .collect(Collectors.joining(" > "));
            } else {
                buf.append(line).append('\n');
            }
        }
        sections.add(new Section(heading, buf.toString().trim()));
        return sections;
    }

    /**
     * Đọc metadata.csv (UTF-8) bằng Commons CSV, nên tiêu đề có dấu phẩy hoặc
     * dấu ngoặc kép vẫn đúng cột. Trả về mỗi dòng là một Map tên cột -> giá trị.
     */
    private List<Map<String, String>> loadMetadata(Path csv) throws IOException {
        List<Map<String, String>> rows = new ArrayList<>();
        if (!Files.exists(csv)) {
            log.warn("Không tìm thấy metadata.csv: {}", csv);
            return rows;
        }
        CSVFormat format = CSVFormat.DEFAULT.builder()
                .setHeader()                 // lấy dòng đầu làm tên cột
                .setSkipHeaderRecord(true)   // không coi dòng đầu là dữ liệu
                .setTrim(true)               // bỏ khoảng trắng thừa
                .setIgnoreEmptyLines(true)   // bỏ dòng trống
                .build();
        try (BufferedReader reader = Files.newBufferedReader(csv, StandardCharsets.UTF_8);
             CSVParser parser = format.parse(reader)) {
            for (CSVRecord rec : parser) {
                rows.add(new LinkedHashMap<>(rec.toMap()));
            }
        }
        return rows;
    }
}