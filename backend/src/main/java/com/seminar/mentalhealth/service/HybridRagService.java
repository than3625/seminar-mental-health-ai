package com.seminar.mentalhealth.service;

import com.seminar.mentalhealth.repository.DocumentSearchRepository;
import com.seminar.mentalhealth.repository.DocumentSearchRepository.KeywordSearchMatch;
import com.seminar.mentalhealth.service.RerankerService.CandidateChunk;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.document.Metadata;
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

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class HybridRagService {

    static final int RETRIEVAL_POOL_SIZE = 10;
    static final int RRF_K = 60;
    static final int MAX_RRF_CANDIDATES = 15;
    static final double RELEVANCE_THRESHOLD = 0.45;
    /** Chỉnh cho khớp giá trị cột topic thật của các tài liệu kỹ thuật thở trong metadata. */
    static final String BREATHING_TOPIC_KEYWORD = "breathing";

    EmbeddingModel embeddingModel;
    EmbeddingStore<TextSegment> embeddingStore;
    DocumentSearchRepository documentSearchRepository;
    RerankerService rerankerService;

    @Data
    @Builder
    public static class RagResult {
        String formattedContext;
        String highestSafetyLevel;       // LEVEL_1, LEVEL_2, LEVEL_3 (chỉ từ chunk vượt ngưỡng)
        double maxRelevanceScore;        // Độ liên quan cao nhất (0.0 - 1.0), KHÔNG gồm điểm thưởng tầng
        int matchedChunkCount;           // Số chunk vượt ngưỡng liên quan
        List<String> retrievedSourceIds; // Để đối chiếu với cột "Nguồn chuẩn" trong bộ test
    }

    public RagResult retrieveKnowledge(String query, int topK) {
        return retrieveKnowledge(query, topK, "LEVEL_1");
    }

    public RagResult retrieveKnowledge(String query, int topK, String targetLevel) {
        String safeTargetLevel = (targetLevel != null && !targetLevel.isBlank()) ? targetLevel : "LEVEL_1";
        log.info("Hybrid RAG (topK={}, targetLevel={}, queryLength={})",
                topK, safeTargetLevel, query == null ? 0 : query.length());

        // 1A. Nhánh vector
        Embedding queryEmbedding = embeddingModel.embed(query).content();
        EmbeddingSearchRequest searchRequest = EmbeddingSearchRequest.builder()
                .queryEmbedding(queryEmbedding)
                .maxResults(RETRIEVAL_POOL_SIZE)
                .build();
        List<EmbeddingMatch<TextSegment>> vectorMatches = embeddingStore.search(searchRequest).matches();

        // 1B. Nhánh từ khóa
        List<KeywordSearchMatch> keywordMatches =
                documentSearchRepository.searchByFullText(query, RETRIEVAL_POOL_SIZE);

        // 2. Hợp nhất bằng RRF
        Map<String, CandidateChunk> candidateMap = new LinkedHashMap<>();
        for (int rank = 0; rank < vectorMatches.size(); rank++) {
            mergeVectorMatch(candidateMap, vectorMatches.get(rank), rank);
        }
        for (int rank = 0; rank < keywordMatches.size(); rank++) {
            mergeKeywordMatch(candidateMap, keywordMatches.get(rank), rank);
        }

        List<CandidateChunk> rrfPool = candidateMap.values().stream()
                .sorted(Comparator.comparingDouble(CandidateChunk::getRrfScore).reversed())
                .limit(MAX_RRF_CANDIDATES)
                .collect(Collectors.toList());

        // 3. Rerank, rồi đảm bảo chỉ dùng một nguồn cho kỹ thuật thở
        List<CandidateChunk> reranked = rerankerService.rerank(query, rrfPool, safeTargetLevel, rrfPool.size());
        List<CandidateChunk> selected = keepSingleBreathingSource(reranked).stream()
                .limit(topK)
                .collect(Collectors.toList());

        // 4. Đóng gói kết quả
        StringBuilder context = new StringBuilder();
        String highestLevel = "LEVEL_1";
        double maxRelevance = 0.0;
        int matched = 0;
        List<String> sourceIds = new ArrayList<>();

        for (int i = 0; i < selected.size(); i++) {
            CandidateChunk chunk = selected.get(i);

            maxRelevance = Math.max(maxRelevance, chunk.getRelevanceScore());
            boolean passed = chunk.getRelevanceScore() >= RELEVANCE_THRESHOLD;
            if (passed) {
                matched++;
                highestLevel = higherLevel(highestLevel, chunk.getRecommendationLevel());
            }
            sourceIds.add(chunk.getSourceId());

            context.append(String.format("[Tài liệu %d]\n", i + 1));
            context.append(String.format("- Tiêu đề: %s\n", chunk.getTitle()));
            context.append(String.format("- Tác giả/Tổ chức: %s\n", chunk.getPublisher()));
            context.append(String.format("- URL: %s\n", chunk.getUrl()));
            context.append(String.format("- Nội dung: %s\n\n", chunk.getText()));

            if (log.isDebugEnabled()) {
                String text = chunk.getText() != null ? chunk.getText() : "";
                String preview = text.length() > 150 ? text.substring(0, 150) + "..." : text;
                log.debug("Doc {} source={} relevance={} rank={} vector={} fts={} level={} | {}",
                        i + 1, chunk.getSourceId(),
                        String.format("%.3f", chunk.getRelevanceScore()),
                        String.format("%.3f", chunk.getFinalScore()),
                        String.format("%.3f", chunk.getVectorScore()),
                        String.format("%.3f", chunk.getKeywordScore()),
                        chunk.getRecommendationLevel(), preview.replace("\n", " "));
            }
        }
        log.info("Hybrid RAG xong: selected={}, matched={}, maxRelevance={}, sources={}",
                selected.size(), matched, String.format("%.3f", maxRelevance), sourceIds);

        return RagResult.builder()
                .formattedContext(context.toString())
                .highestSafetyLevel(highestLevel)
                .maxRelevanceScore(maxRelevance)
                .matchedChunkCount(matched)
                .retrievedSourceIds(sourceIds)
                .build();
    }

    private void mergeVectorMatch(Map<String, CandidateChunk> map, EmbeddingMatch<TextSegment> match, int rank) {
        Metadata md = match.embedded().metadata();
        String chunkId = md.getString("chunk_id") != null ? md.getString("chunk_id") : match.embeddingId();

        CandidateChunk candidate = map.computeIfAbsent(chunkId, id -> CandidateChunk.builder()
                .chunkId(id)
                .sourceId(orEmpty(md.getString("source_id")))
                .text(match.embedded().text())
                .title(orDefault(md.getString("title"), "Tài liệu chuyên môn"))
                .publisher(orDefault(md.getString("publisher"), "Nguồn uy tín"))
                .url(orEmpty(md.getString("url")))
                .recommendationLevel(orDefault(md.getString("recommendation_level"), "LEVEL_1"))
                .topic(orEmpty(md.getString("topic")))
                .fileName(orEmpty(md.getString("file_name")))
                .build());

        candidate.setVectorScore(match.score());
        candidate.setRrfScore(candidate.getRrfScore() + 1.0 / (RRF_K + rank + 1));
    }

    private void mergeKeywordMatch(Map<String, CandidateChunk> map, KeywordSearchMatch kw, int rank) {
        CandidateChunk candidate = map.computeIfAbsent(kw.getChunkId(), id -> CandidateChunk.builder()
                .chunkId(id)
                .sourceId(orEmpty(kw.getSourceId()))
                .text(kw.getText())
                .title(kw.getTitle())
                .publisher(kw.getPublisher())
                .url(kw.getUrl())
                .recommendationLevel(kw.getRecommendationLevel())
                .topic(kw.getTopic())
                .fileName(kw.getFileName())
                .build());

        candidate.setKeywordScore(kw.getFtsScore());
        candidate.setRrfScore(candidate.getRrfScore() + 1.0 / (RRF_K + rank + 1));
    }

    /** Giữ các chunk không phải thở; với chunk thở chỉ giữ cùng source_id với chunk thở xếp cao nhất. */
    private List<CandidateChunk> keepSingleBreathingSource(List<CandidateChunk> ranked) {
        String breathingSource = null;
        List<CandidateChunk> out = new ArrayList<>();
        for (CandidateChunk chunk : ranked) {
            if (isBreathing(chunk)) {
                if (breathingSource == null) {
                    breathingSource = chunk.getSourceId();
                }
                if (!breathingSource.equals(chunk.getSourceId())) {
                    continue;
                }
            }
            out.add(chunk);
        }
        return out;
    }

    private boolean isBreathing(CandidateChunk chunk) {
        return chunk.getTopic() != null
                && chunk.getTopic().toLowerCase(Locale.ROOT).contains(BREATHING_TOPIC_KEYWORD);
    }

    private String higherLevel(String current, String candidate) {
        int a = levelRank(current);
        int b = levelRank(candidate);
        return b > a ? candidate.trim().toUpperCase(Locale.ROOT) : current;
    }

    private int levelRank(String level) {
        if (level == null) return 1;
        return switch (level.trim().toUpperCase(Locale.ROOT)) {
            case "LEVEL_3" -> 3;
            case "LEVEL_2" -> 2;
            default -> 1;
        };
    }

    private String orDefault(String value, String fallback) {
        return (value != null && !value.isBlank()) ? value : fallback;
    }

    private String orEmpty(String value) {
        return value != null ? value : "";
    }
}