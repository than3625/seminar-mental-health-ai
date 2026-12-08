package com.seminar.mentalhealth.service;

import com.seminar.mentalhealth.entity.MoodRecord;
import com.seminar.mentalhealth.repository.MoodRecordRepository;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
    static final double MIN_JOURNAL_SIMILARITY = 0.55;
    static final long CACHE_TTL_MILLIS = 30 * 60 * 1000L; // Cache 30 phút cho mỗi phiên chat
    static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    // Cache phần phân tích xu hướng Mood theo sessionId để không query SQL lặp lại trong cùng phiên chat
    record CachedMoodAnalysis(Long userId, String summary, long cachedAtMillis) {}
    Map<Long, CachedMoodAnalysis> sessionMoodCache = new ConcurrentHashMap<>();


    public String buildRecentUserContext(Long sessionId, Long userId, String currentUserPrompt) {
        // Lấy phần phân tích Mood 7 ngày
        String moodTrendContext = getOrBuildMoodTrend(sessionId, userId);

        // Tìm các đoạn nhật ký liên quan nhất với câu hỏi hiện tại
        List<EmbeddingMatch<TextSegment>> relevantJournals = journalEmbeddingService.searchRelevantJournals(
                userId,
                currentUserPrompt,
                CONTEXT_DAYS,
                TOP_K_JOURNAL_CHUNKS,
                MIN_JOURNAL_SIMILARITY
        );

        if (moodTrendContext.isEmpty() && relevantJournals.isEmpty()) {
            return String.format("Người dùng chưa có dữ liệu tâm trạng và nhật ký nào trong %d ngày qua.", CONTEXT_DAYS);
        }

        StringBuilder fullContext = new StringBuilder();
        if (!moodTrendContext.isEmpty()) {
            fullContext.append(moodTrendContext).append("\n");
        }

        if (!relevantJournals.isEmpty()) {
            fullContext.append(String.format("\n2. Trích đoạn nhật ký cá nhân liên quan (trong %d ngày qua):\n", CONTEXT_DAYS));
            for (EmbeddingMatch<TextSegment> match : relevantJournals) {
                fullContext.append("- ").append(match.embedded().text()).append("\n");
            }
        }

        return fullContext.toString().trim();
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

    private String getOrBuildMoodTrend(Long sessionId, Long userId) {
        long now = System.currentTimeMillis();

        if (sessionId != null) {
            CachedMoodAnalysis cached = sessionMoodCache.get(sessionId);
            if (cached != null && cached.userId().equals(userId) && (now - cached.cachedAtMillis()) < CACHE_TTL_MILLIS) {
                return cached.summary();
            }
        }

        String freshAnalysis = analyzeMoodRecordsInDays(userId, CONTEXT_DAYS);

        if (sessionId != null) {
            sessionMoodCache.put(sessionId, new CachedMoodAnalysis(userId, freshAnalysis, now));
        }

        return freshAnalysis;
    }

    private String analyzeMoodRecordsInDays(Long userId, int days) {
        LocalDateTime since = LocalDateTime.now().minusDays(days);
        List<MoodRecord> records = moodRecordRepository.findByUser_UserIdAndRecordedAtAfterOrderByRecordedAtDesc(userId, since);

        if (records.isEmpty()) {
            return "";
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

        return sb.toString();
    }
}