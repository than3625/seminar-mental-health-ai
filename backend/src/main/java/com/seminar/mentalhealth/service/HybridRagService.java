package com.seminar.mentalhealth.service;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.EmbeddingStore;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class HybridRagService {

    EmbeddingModel embeddingModel;
    EmbeddingStore<TextSegment> embeddingStore;

    @Data
    @Builder
    public static class RagResult {
        String formattedContext;
        String highestSafetyLevel; // LEVEL_1, LEVEL_2, LEVEL_3
    }

    public RagResult retrieveKnowledge(String query, int topK) {
        log.info("Nhúng câu hỏi và truy xuất tài liệu RAG (topK={})", topK);
        Embedding queryEmbedding = embeddingModel.embed(query).content();

        EmbeddingSearchRequest searchRequest = EmbeddingSearchRequest.builder()
                .queryEmbedding(queryEmbedding)
                .maxResults(topK)
                .build();

        List<EmbeddingMatch<TextSegment>> matches = embeddingStore.search(searchRequest).matches();

        StringBuilder contextBuilder = new StringBuilder();
        String highestLevel = "LEVEL_1";

        for (int i = 0; i < matches.size(); i++) {
            var match = matches.get(i);
            var metadata = match.embedded().metadata();

            String title = metadata.getString("title") != null ? metadata.getString("title") : "Tài liệu chuyên môn";
            String publisher = metadata.getString("publisher") != null ? metadata.getString("publisher") : "Nguồn uy tín";
            String url = metadata.getString("url") != null ? metadata.getString("url") : "";
            String level = metadata.getString("recommendation_level") != null
                    ? metadata.getString("recommendation_level") : "LEVEL_1";

            // Cập nhật mức độ cảnh báo cao nhất từ các chunk truy xuất được
            if ("LEVEL_3".equalsIgnoreCase(level)) {
                highestLevel = "LEVEL_3";
            } else if ("LEVEL_2".equalsIgnoreCase(level) && !"LEVEL_3".equals(highestLevel)) {
                highestLevel = "LEVEL_2";
            }

            contextBuilder.append(String.format("[Tài liệu %d]\n", i + 1));
            contextBuilder.append(String.format("- Tiêu đề: %s\n", title));
            contextBuilder.append(String.format("- Tác giả/Tổ chức: %s\n", publisher));
            contextBuilder.append(String.format("- URL: %s\n", url));
            contextBuilder.append(String.format("- Nội dung: %s\n\n", match.embedded().text()));

            String text = match.embedded().text();
            String previewText = text.length() > 150 ? text.substring(0, 150) + "..." : text;
            log.info("--- TÀI LIỆU {} (Độ khớp: {}, Level: {}) ---", i + 1, match.score(), level);
            log.info("Nguồn file: {} | Chủ đề: {}", metadata.getString("file_name"), metadata.getString("topic"));
            log.info("Trích đoạn: {}", previewText.replace("\n", " "));
        }

        return RagResult.builder()
                .formattedContext(contextBuilder.toString())
                .highestSafetyLevel(highestLevel)
                .build();
    }
}