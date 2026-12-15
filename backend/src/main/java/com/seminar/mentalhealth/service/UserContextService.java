package com.seminar.mentalhealth.service;

import com.seminar.mentalhealth.entity.MoodRecord;
import com.seminar.mentalhealth.repository.MoodRecordRepository;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class UserContextService {
    MoodRecordRepository moodRecordRepository;
    JournalEmbeddingService journalEmbeddingService;

    static final int CONTEXT_DAYS = 7;
    static final int TOP_K_JOURNAL_CHUNKS = 3;
    static final double MIN_JOURNAL_SIMILARITY = 0.5;
    static final long CACHE_TTL_MILLIS = 30 * 60 * 1000L; // Cache 30 phút cho mỗi phiên chat
    static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    static final Set<String> NEGATIVE_MOODS = Set.of("anxious", "sad", "angry");

    // Cache phần phân tích xu hướng Mood theo sessionId để không query SQL lặp lại trong cùng phiên chat
    record CachedMoodAnalysis(
            Long userId,
            String summary,
            int highestRecentNegativeScore,
            boolean hasNegativeTrend,
            long cachedAtMillis) {}
    Map<Long, CachedMoodAnalysis> sessionMoodCache = new ConcurrentHashMap<>();

    @Builder
    public record UserContextResult(
            String moodTrendContext,
            String journalContext,
            String fullFormattedContext,
            double maxJournalScore,
            int highestRecentNegativeMoodScore,
            boolean hasNegativeMoodTrend
    ) {}
    public String buildRecentUserContext(Long userId){
        return buildRecentUserContext(null, userId, null);
    }
    public String buildRecentUserContext(Long sessionId, Long userId, String currentUserPrompt) {
        return buildStructuredUserContext(sessionId, userId, currentUserPrompt).fullFormattedContext();
    }
    public UserContextResult buildStructuredUserContext(Long sessionId, Long userId, String currentUserPrompt){
        CachedMoodAnalysis moodAnalysis = getOrBuildMoodAnalysis(sessionId, userId);
        String moodTrendContext = moodAnalysis.summary();

        List<EmbeddingMatch<TextSegment>> relevantJournals = journalEmbeddingService.searchRelevantJournals(
                userId,
                currentUserPrompt,
                CONTEXT_DAYS,
                TOP_K_JOURNAL_CHUNKS,
                MIN_JOURNAL_SIMILARITY
        );

        double maxJournalScore = relevantJournals.stream()
                .mapToDouble(EmbeddingMatch::score)
                .max()
                .orElse(0.0);

        StringBuilder journalSb = new StringBuilder();
        if (!relevantJournals.isEmpty()) {
            journalSb.append(String.format("Trích đoạn nhật ký cá nhân liên quan (trong %d ngày qua):\n", CONTEXT_DAYS));
            for (EmbeddingMatch<TextSegment> match : relevantJournals) {
                journalSb.append("- ").append(match.embedded().text()).append("\n");
            }
        }
        String journalContext = journalSb.toString().trim();

        StringBuilder fullContext = new StringBuilder();
        if (!moodTrendContext.isEmpty()) {
            fullContext.append(moodTrendContext).append("\n");
        }
        if (!journalContext.isEmpty()) {
            fullContext.append("\n2. ").append(journalContext).append("\n");
        }

        String formatted = fullContext.isEmpty()
                ? String.format("Người dùng chưa có dữ liệu tâm trạng và nhật ký nào trong %d ngày qua.", CONTEXT_DAYS)
                : fullContext.toString().trim();

        return UserContextResult.builder()
                .moodTrendContext(moodTrendContext)
                .journalContext(journalContext)
                .fullFormattedContext(formatted)
                .maxJournalScore(maxJournalScore)
                .highestRecentNegativeMoodScore(moodAnalysis.highestRecentNegativeScore())
                .hasNegativeMoodTrend(moodAnalysis.hasNegativeTrend())
                .build();
    }

    /**
     * Gọi hàm này bên MoodRecordService khi user tạo/sửa/xóa MoodRecord
     * để xóa cache cũ nếu user cập nhật tâm trạng ngay giữa phiên chat
     */
    public void evictMoodCacheByUser(Long userId) {
        if (userId != null) {
            sessionMoodCache.entrySet().removeIf(entry -> userId.equals(entry.getValue().userId()));
        }
    }

    private CachedMoodAnalysis getOrBuildMoodAnalysis(Long sessionId, Long userId) {
        long now = System.currentTimeMillis();

        if (sessionId != null) {
            CachedMoodAnalysis cached = sessionMoodCache.get(sessionId);
            if (cached != null && cached.userId().equals(userId) && (now - cached.cachedAtMillis()) < CACHE_TTL_MILLIS) {
                return cached;
            }
        }

        CachedMoodAnalysis fresh = analyzeMoodRecordsInDays(userId, CONTEXT_DAYS, now);

        if (sessionId != null) {
            sessionMoodCache.put(sessionId, fresh);
        }

        return fresh;
    }

    private CachedMoodAnalysis analyzeMoodRecordsInDays(Long userId, int days, long nowMillis) {
        LocalDateTime since = LocalDateTime.now().minusDays(days);
        List<MoodRecord> records = moodRecordRepository.findByUser_UserIdAndRecordedAtAfterOrderByRecordedAtDesc(userId, since);

        if (records.isEmpty()) {
            return new CachedMoodAnalysis(userId, "", 0, false, nowMillis);
        }

        StringBuilder sb = new StringBuilder();
        sb.append(String.format("1. Diễn biến tâm trạng trong %d ngày qua (tổng %d lượt ghi nhận, thang mức độ 1-10):\n",
                days, records.size()));

        // Gom các bản ghi trong cùng 1 ngày lại thành 1 dòng cho gọn token
        Map<LocalDate, List<MoodRecord>> recordsByDate = records.stream()
                .collect(Collectors.groupingBy(
                        r -> r.getRecordedAt().toLocalDate(),
                        LinkedHashMap::new,
                        Collectors.toList()
                ));

        for (Map.Entry<LocalDate, List<MoodRecord>> dayEntry : recordsByDate.entrySet()) {
            String dateStr = dayEntry.getKey().format(DATE_FORMATTER);
            String dayMoods = dayEntry.getValue().stream()
                    .map(r -> String.format("%s (%d/10)", r.getMoodLabel(), r.getScore()))
                    .collect(Collectors.joining(", "));
            sb.append(String.format("- [%s]: %s\n", dateStr, dayMoods));
        }

        // Thống kê tần suất & điểm trung bình theo từng nhãn cảm xúc
        Map<String, List<MoodRecord>> groupedByLabel = records.stream()
                .collect(Collectors.groupingBy(
                        r -> (r.getMoodLabel() != null && !r.getMoodLabel().isBlank()) ? r.getMoodLabel().trim() : "Khác",
                        LinkedHashMap::new,
                        Collectors.toList()
                ));

        String labelStats = groupedByLabel.entrySet().stream()
                .sorted((e1, e2) -> Integer.compare(e2.getValue().size(), e1.getValue().size()))
                .map(entry -> {
                    String label = entry.getKey();
                    List<MoodRecord> list = entry.getValue(); // đang xếp từ mới -> cũ
                    double avg = list.stream().mapToInt(MoodRecord::getScore).average().orElse(0.0);

                    // So sánh cường độ lần gần nhất với trung bình của chính nhãn đó để bắt xu hướng tăng/giảm
                    String trendNote = "";
                    if (list.size() >= 2) {
                        int latestScore = list.get(0).getScore();
                        if (latestScore - avg >= 1.5) {
                            trendNote = ", đang tăng cao gần đây";
                        } else if (avg - latestScore >= 1.5) {
                            trendNote = ", đang giảm dần gần đây";
                        }
                    }

                    return String.format("%s (%d lần, TB: %.1f/10%s)", label, list.size(), avg, trendNote);
                })
                .collect(Collectors.joining(" | "));

        sb.append(String.format("=> Phân tích xu hướng %d ngày: %s.", days, labelStats));

        // Tính tín hiệu nguy cơ cho SafetyTriageService
        int highestNegativeScore = records.stream()
                .filter(r -> r.getMoodLabel() != null && NEGATIVE_MOODS.contains(r.getMoodLabel().trim().toLowerCase()))
                .mapToInt(MoodRecord::getScore)
                .max()
                .orElse(0);
        long negativeCount = records.stream()
                .filter(r -> r.getMoodLabel() != null && NEGATIVE_MOODS.contains(r.getMoodLabel().trim().toLowerCase()))
                .count();
        boolean hasNegativeTrend = negativeCount >= 2 && ((double) negativeCount / records.size() >= 0.5);

        return new CachedMoodAnalysis(userId, sb.toString(), highestNegativeScore, hasNegativeTrend, nowMillis);
    }
}