package com.seminar.mentalhealth.service;

import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.experimental.FieldDefaults;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@Service
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class RerankerService {

    /** Điểm ngữ nghĩa ước lượng khi chunk chỉ được tìm thấy bởi FTS (chưa có vectorScore). */
    static final double FTS_ONLY_SEMANTIC_BASELINE = 0.35;
    static final double HYBRID_BONUS = 0.06;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CandidateChunk {
        String chunkId;
        String sourceId;
        String text;
        String title;
        String publisher;
        String url;
        String recommendationLevel;
        String topic;
        String fileName;

        double vectorScore;     // Cosine similarity từ pgvector (0.0 - 1.0)
        double keywordScore;    // Điểm FTS đã chuẩn hóa (0.0 - 1.0)
        double rrfScore;        // Điểm Reciprocal Rank Fusion (chỉ dùng chọn pool)
        double relevanceScore;  // Độ liên quan thuần (không có điểm thưởng tầng) -> dùng cho ngưỡng
        double finalScore;      // Điểm xếp hạng (có điểm thưởng tầng) -> chỉ dùng để sắp xếp
    }

    public List<CandidateChunk> rerank(String query, List<CandidateChunk> candidates,
                                       String targetLevel, int topK) {
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }

        Set<String> queryTokens = tokenize(query);
        String normalizedTarget = normalizeLevel(targetLevel);

        for (CandidateChunk candidate : candidates) {
            double semantic = candidate.getVectorScore() > 0
                    ? candidate.getVectorScore()
                    : FTS_ONLY_SEMANTIC_BASELINE;
            double overlap = computeTokenOverlap(queryTokens, candidate.getText());
            double hybridBonus = (candidate.getVectorScore() > 0 && candidate.getKeywordScore() > 0)
                    ? HYBRID_BONUS : 0.0;
            double levelBoost = computeLevelAlignmentBoost(normalizedTarget, candidate.getRecommendationLevel());

            candidate.setRelevanceScore(clamp01(0.80 * semantic + 0.20 * overlap + hybridBonus));
            candidate.setFinalScore(clamp01(0.65 * semantic + 0.20 * overlap + levelBoost + hybridBonus));
        }

        return candidates.stream()
                .sorted(Comparator.comparingDouble(CandidateChunk::getFinalScore).reversed()
                        .thenComparing(Comparator.comparingDouble(CandidateChunk::getRelevanceScore).reversed())
                        .thenComparing(Comparator.comparingDouble(CandidateChunk::getRrfScore).reversed()))
                .limit(topK)
                .collect(Collectors.toList());
    }

    /**
     * Điểm thưởng/phạt theo tầng. Hình phạt được giữ nhẹ để các câu hỏi thường ngày
     * vẫn lấy được nguồn LEVEL_3 khi cần (ví dụ PFA, danh bạ hỗ trợ).
     */
    private double computeLevelAlignmentBoost(String targetLevel, String docLevel) {
        String actual = normalizeLevel(docLevel);

        if ("LEVEL_3".equals(targetLevel)) {
            if ("LEVEL_3".equals(actual)) return 0.25;
            if ("LEVEL_2".equals(actual)) return 0.05;
            return -0.10;
        }
        if ("LEVEL_2".equals(targetLevel)) {
            if ("LEVEL_2".equals(actual)) return 0.12;
            if ("LEVEL_1".equals(actual)) return 0.03;
            return -0.05;
        }
        if ("LEVEL_1".equals(actual)) return 0.08;
        if ("LEVEL_2".equals(actual)) return 0.02;
        return -0.08;
    }

    private String normalizeLevel(String level) {
        return (level != null && !level.isBlank()) ? level.trim().toUpperCase(Locale.ROOT) : "LEVEL_1";
    }

    private double computeTokenOverlap(Set<String> queryTokens, String docText) {
        if (queryTokens.isEmpty() || docText == null || docText.isBlank()) {
            return 0.0;
        }
        Set<String> docTokens = tokenize(docText);
        long matched = queryTokens.stream().filter(docTokens::contains).count();
        return (double) matched / queryTokens.size();
    }

    private Set<String> tokenize(String text) {
        if (text == null || text.isBlank()) {
            return Set.of();
        }
        return Arrays.stream(text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}-]+"))
                .filter(token -> token.length() >= 2)
                .collect(Collectors.toCollection(HashSet::new));
    }

    private double clamp01(double value) {
        return Math.min(1.0, Math.max(0.0, value));
    }
}