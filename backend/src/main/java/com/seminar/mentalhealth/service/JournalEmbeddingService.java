package com.seminar.mentalhealth.service;

import com.seminar.mentalhealth.entity.Journal;
import com.seminar.mentalhealth.entity.MoodRecord;
import dev.langchain4j.data.document.Document;
import dev.langchain4j.data.document.DocumentSplitter;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.document.splitter.DocumentSplitters;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.EmbeddingStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

import static dev.langchain4j.store.embedding.filter.MetadataFilterBuilder.metadataKey;

@Slf4j
@Service
public class JournalEmbeddingService {

    private final EmbeddingModel embeddingModel;
    private final EmbeddingStore<TextSegment> journalEmbeddingStore;

    private static final int CHUNK_SIZE = 400;
    private static final int CHUNK_OVERLAP = 50;
    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    public JournalEmbeddingService(
            EmbeddingModel embeddingModel,
            @Qualifier("journalEmbeddingStore") EmbeddingStore<TextSegment> journalEmbeddingStore
    ) {
        this.embeddingModel = embeddingModel;
        this.journalEmbeddingStore = journalEmbeddingStore;
    }

    /**
     * Dùng chung cho cả Create và Update:
     * Xóa các chunk cũ của journalId (nếu có) -> Cắt chunk mới -> Nhúng và lưu vào pgvector
     */
    public void upsertJournalEmbedding(Journal journal) {
        if (journal == null || journal.getJournalId() == null) {
            return;
        }

        // dọn sạch vector cũ trước để tránh trùng lặp khi update
        removeJournalEmbedding(journal.getJournalId());

        if (journal.getContent() == null || journal.getContent().isBlank()) {
            return;
        }

        // Lấy thông tin User và Mood từ MoodRecord
        MoodRecord moodRecord = journal.getMoodRecord();
        Long userId = moodRecord.getUser().getUserId();
        LocalDateTime recordedAt = moodRecord.getRecordedAt() != null ? moodRecord.getRecordedAt() : LocalDateTime.now();

        long recordedTimestamp = recordedAt.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
        String dateStr = recordedAt.format(DATE_FORMATTER);
        String moodInfo = String.format("%s (%d/10)", moodRecord.getMoodLabel(), moodRecord.getScore());
        String title = (journal.getTitle() != null && !journal.getTitle().isBlank())
                ? journal.getTitle().trim()
                : "Không tiêu đề";

        // Gắn đầy đủ Metadata để phục vụ lọc bảo mật theo user_id và xóa khi CRUD
        Metadata metadata = new Metadata();
        metadata.put("user_id", String.valueOf(userId));
        metadata.put("journal_id", String.valueOf(journal.getJournalId()));
        metadata.put("record_id", String.valueOf(moodRecord.getRecordId()));
        metadata.put("recorded_timestamp", recordedTimestamp);
        metadata.put("title", title);
        metadata.put("mood_info", moodInfo);
        metadata.put("date", dateStr);

        // Ghép thêm ngữ cảnh đầu bài để mọi chunk sau khi cắt đều giữ được thông tin ngày & cảm xúc
        String enrichedContent = String.format("[%s | Tâm trạng: %s | Tiêu đề: %s]\n%s",
                dateStr, moodInfo, title, journal.getContent().trim());

        Document document = Document.from(enrichedContent, metadata);
        DocumentSplitter splitter = DocumentSplitters.recursive(CHUNK_SIZE, CHUNK_OVERLAP);
        List<TextSegment> segments = splitter.split(document);

        if (!segments.isEmpty()) {
            List<Embedding> embeddings = embeddingModel.embedAll(segments).content();
            journalEmbeddingStore.addAll(embeddings, segments);
            log.info("Đã nhúng {} chunk cho journalId={} (userId={})", segments.size(), journal.getJournalId(), userId);
        }
    }

    /**
     * Xóa toàn bộ chunk thuộc về một journalId trong pgvector
     */
    public void removeJournalEmbedding(Long journalId) {
        if (journalId == null) {
            return;
        }
        journalEmbeddingStore.removeAll(
                metadataKey("journal_id").isEqualTo(String.valueOf(journalId))
        );
        log.info("Đã xóa các vector embedding của journalId={}", journalId);
    }

    /**
     * Truy xuất các đoạn nhật ký liên quan nhất của riêng user đó
     */
    public List<EmbeddingMatch<TextSegment>> searchRelevantJournals(
            Long userId,
            String queryText,
            int daysLimit,
            int maxResults,
            double minScore
    ) {
        if (queryText == null || queryText.isBlank()) {
            return List.of();
        }
        long cutoffTimestamp = java.time.LocalDateTime.now()
                .minusDays(daysLimit)
                .atZone(java.time.ZoneId.systemDefault())
                .toInstant()
                .toEpochMilli();

        Embedding queryEmbedding = embeddingModel.embed(queryText).content();

        var filter = metadataKey("user_id").isEqualTo(String.valueOf(userId))
                .and(metadataKey("recorded_timestamp").isGreaterThanOrEqualTo(cutoffTimestamp));

        EmbeddingSearchRequest searchRequest = EmbeddingSearchRequest.builder()
                .queryEmbedding(queryEmbedding)
                .filter(filter)
                .maxResults(maxResults)
                .minScore(minScore)
                .build();

        return journalEmbeddingStore.search(searchRequest).matches();
    }
}