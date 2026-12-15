package com.seminar.mentalhealth.repository;

import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

@Slf4j
@Repository
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class DocumentSearchRepository {

    static final int MAX_QUERY_TOKENS = 12;

    JdbcTemplate jdbcTemplate;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class KeywordSearchMatch {
        String chunkId;
        String sourceId;
        String text;
        String title;
        String publisher;
        String url;
        String recommendationLevel;
        String topic;
        String fileName;
        double ftsScore; // ts_rank_cd đã chuẩn hóa về 0..1 (KHÔNG phải BM25)
    }

    /**
     * Full-Text Search PostgreSQL. Từ khóa được nối bằng OR để câu hỏi dài vẫn có kết quả
     * (plainto_tsquery nối bằng AND nên hầu như không khớp).
     * Cần chỉ mục (chạy một lần):
     *   CREATE INDEX IF NOT EXISTS idx_mhd_fts
     *   ON mental_health_documents USING GIN (to_tsvector('simple', COALESCE(text, '')));
     */
    public List<KeywordSearchMatch> searchByFullText(String query, int limit) {
        String tsInput = buildOrQuery(query);
        if (tsInput.isEmpty()) {
            return Collections.emptyList();
        }

        String sql = """
            WITH q AS (SELECT websearch_to_tsquery('simple', ?) AS tsq)
            SELECT
                COALESCE(metadata::jsonb ->> 'chunk_id', embedding_id::text) AS chunk_id,
                COALESCE(metadata::jsonb ->> 'source_id', '') AS source_id,
                text,
                COALESCE(metadata::jsonb ->> 'title', 'Tài liệu chuyên môn') AS title,
                COALESCE(metadata::jsonb ->> 'publisher', 'Nguồn uy tín') AS publisher,
                COALESCE(metadata::jsonb ->> 'url', '') AS url,
                COALESCE(metadata::jsonb ->> 'recommendation_level', 'LEVEL_1') AS recommendation_level,
                COALESCE(metadata::jsonb ->> 'topic', '') AS topic,
                COALESCE(metadata::jsonb ->> 'file_name', '') AS file_name,
                ts_rank_cd(to_tsvector('simple', COALESCE(text, '')), q.tsq, 32) AS rank_score
            FROM mental_health_documents, q
            WHERE to_tsvector('simple', COALESCE(text, '')) @@ q.tsq
            ORDER BY rank_score DESC
            LIMIT ?
            """;

        try {
            return jdbcTemplate.query(sql, (rs, rowNum) -> KeywordSearchMatch.builder()
                    .chunkId(rs.getString("chunk_id"))
                    .sourceId(rs.getString("source_id"))
                    .text(rs.getString("text"))
                    .title(rs.getString("title"))
                    .publisher(rs.getString("publisher"))
                    .url(rs.getString("url"))
                    .recommendationLevel(rs.getString("recommendation_level"))
                    .topic(rs.getString("topic"))
                    .fileName(rs.getString("file_name"))
                    .ftsScore(rs.getDouble("rank_score"))
                    .build(), tsInput, limit);
        } catch (DataAccessException e) {
            log.warn("Full-Text Search thất bại, chỉ dùng nhánh vector: {}", e.getMessage(), e);
            return Collections.emptyList();
        }
    }

    /** "a b c" -> "a or b or c"; bỏ dấu gạch đầu từ (tránh bị hiểu là toán tử NOT). */
    private String buildOrQuery(String query) {
        if (query == null || query.isBlank()) {
            return "";
        }
        return Arrays.stream(query.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}-]+"))
                .map(token -> token.replaceAll("^-+|-+$", ""))
                .filter(token -> token.length() >= 2)
                .distinct()
                .limit(MAX_QUERY_TOKENS)
                .collect(Collectors.joining(" or "));
    }
}