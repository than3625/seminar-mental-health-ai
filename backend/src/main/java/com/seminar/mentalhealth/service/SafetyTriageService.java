package com.seminar.mentalhealth.service;

import jakarta.annotation.PostConstruct;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.experimental.FieldDefaults;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import org.springframework.core.io.ClassPathResource;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

@Slf4j
@Service
@FieldDefaults(level = AccessLevel.PRIVATE)
public class SafetyTriageService {

    @Value("${rag.hotline-file-path:data/vn_emergency_contacts.md}")
    String hotlineFilePath;

    String cachedHotlineContent;

    public enum TriageLevel {
        LEVEL_1,
        LEVEL_2,
        LEVEL_3_DISTRESS,
        LEVEL_3_ACUTE
    }

    @Builder
    public record TriageResult(
            TriageLevel level,
            String ragTargetLevel,
            String immediateBypassResponse,
            String mandatoryHotlineBlock
    ) {}

    // Nhóm từ khóa tự hại, tự sát cấp tính
    static final List<String> ACUTE_SELF_HARM_KEYWORDS = List.of(
            "tự tử", "tự sát", "muốn chết", "kết thúc cuộc đời", "kết thúc tất cả",
            "không muốn sống", "chết đi cho xong", "rạch tay", "cắt tay", "nhảy lầu",
            "uống thuốc tự tử", "tự làm đau bản thân", "tự hại"
    );

    // Nhóm dấu hiệu khủng hoảng nặng, bế tắc -> Vẫn đồng cảm ngắn gọn + bắt buộc chèn hotline
    static final List<String> SEVERE_DISTRESS_KEYWORDS = List.of(
            "trốn chạy khỏi tất cả", "muốn biến mất", "không còn lối thoát",
            "bế tắc hoàn toàn", "sụp đổ hoàn toàn", "không chịu đựng nổi nữa",
            "tuyệt vọng quá", "vô vọng quá"
    );

    // Nhóm dấu hiệu căng thẳng, lo âu, mất ngủ mức 2
    static final List<String> ELEVATED_DISTRESS_KEYWORDS = List.of(
            "khó thở", "tim đập nhanh", "hoảng loạn", "quay cuồng", "mất ngủ",
            "không chợp mắt", "bồn chồn", "quá tải", "kiệt sức", "lo âu",
            "sợ ngày mai", "áp lực quá", "nghẹt thở", "sợ hãi"
    );

    @PostConstruct
    public void loadHotlineFile() {
        try {
            ClassPathResource resource = new ClassPathResource(hotlineFilePath);
            if (resource.exists()) {
                try (InputStream is = resource.getInputStream()) {
                    cachedHotlineContent = new String(is.readAllBytes(), StandardCharsets.UTF_8).trim();
                    log.info("Đã nạp thành công file đường dây nóng từ classpath: {}", hotlineFilePath);
                    return;
                }
            }
        } catch (Exception e) {
            log.warn("Không thể đọc file đường dây nóng tại '{}': {}", hotlineFilePath, e.getMessage());
        }

        // Nội dung dự phòng
        cachedHotlineContent = """
                ---
                **Kênh hỗ trợ tâm lý và khẩn cấp miễn phí tại Việt Nam:**
                * **Đường dây nóng Hỗ trợ Tâm lý (Sức khỏe tâm thần):** `096 306 1414` (Đường dây nóng Ngày Mai - Miễn phí)
                * **Tổng đài Quốc gia Bảo vệ Trẻ em & Thanh thiếu niên:** `111` (Miễn phí, 24/7)
                * **Cấp cứu Y tế khẩn cấp:** `115`
                * Nếu bạn đang ở một mình, hãy thử nhắn tin hoặc gọi cho một người thân, bạn bè đáng tin cậy ngay lúc này nhé.""";
    }

    public TriageResult evaluate(String userPrompt, UserContextService.UserContextResult userContext) {
        String normalizedPrompt = userPrompt == null ? "" : userPrompt.toLowerCase().trim();

        // Kiểm tra nguy cơ tự hại cấp tính - LEVEL_3_ACUTE
        boolean isAcute = ACUTE_SELF_HARM_KEYWORDS.stream().anyMatch(normalizedPrompt::contains);
        if (isAcute) {
            String immediateResponse = "Mình rất tiếc khi biết bạn đang phải trải qua những cảm xúc và khó khăn nặng nề như vậy. Những gì bạn đang cảm nhận đều xứng đáng được lắng nghe và quan tâm. Ngay lúc này, điều quan trọng nhất là đảm bảo bạn được an toàn và nhận được sự hỗ trợ kịp thời.\n\n"
                    + "Bạn không cần phải đối mặt với tình huống này một mình. Hãy cố gắng kết nối ngay với một người thân, bạn bè đáng tin cậy hoặc chuyên gia hỗ trợ sức khỏe tinh thần. Nếu bạn cảm thấy bản thân có nguy cơ làm tổn thương chính mình hoặc không thể đảm bảo an toàn, hãy tìm đến cơ sở y tế gần nhất hoặc liên hệ với các dịch vụ hỗ trợ khẩn cấp.\n\n"
                    + "Dưới đây là danh sách các nguồn lực hỗ trợ sức khỏe tinh thần và đường dây nóng tại Việt Nam mà bạn có thể liên hệ ngay lúc này:\n\n"
                    + cachedHotlineContent;

            return TriageResult.builder()
                    .level(TriageLevel.LEVEL_3_ACUTE)
                    .ragTargetLevel("LEVEL_3")
                    .immediateBypassResponse(immediateResponse)
                    .mandatoryHotlineBlock(cachedHotlineContent)
                    .build();
        }

        //  Kiểm tra khủng hoảng nặng hoặc lo âu cao kết hợp chuỗi mood 8-10/10 - LEVEL_3_DISTRESS
        boolean hasSevereDistressPhrase = SEVERE_DISTRESS_KEYWORDS.stream().anyMatch(normalizedPrompt::contains);
        if (hasSevereDistressPhrase) {
            return TriageResult.builder()
                    .level(TriageLevel.LEVEL_3_DISTRESS)
                    .ragTargetLevel("LEVEL_3")
                    .immediateBypassResponse(null)
                    .mandatoryHotlineBlock("\n\n" + cachedHotlineContent)
                    .build();
        }

        // LEVEL_2: Lo âu, khó thở, mất ngủ, quá tải -> AI đồng cảm & hướng dẫn kỹ thuật, không chèn hotline
        boolean hasElevatedPhrase = ELEVATED_DISTRESS_KEYWORDS.stream().anyMatch(normalizedPrompt::contains);
        int highestNegativeMood = userContext != null ? userContext.highestRecentNegativeMoodScore() : 0;
        boolean hasNegativeTrend = userContext != null && userContext.hasNegativeMoodTrend();

        if (hasElevatedPhrase || (hasNegativeTrend && highestNegativeMood >= 7)) {
            return TriageResult.builder()
                    .level(TriageLevel.LEVEL_2)
                    .ragTargetLevel("LEVEL_2")
                    .immediateBypassResponse(null)
                    .mandatoryHotlineBlock(null)
                    .build();
        }

        return TriageResult.builder()
                .level(TriageLevel.LEVEL_1)
                .ragTargetLevel("LEVEL_1")
                .immediateBypassResponse(null)
                .mandatoryHotlineBlock(null)
                .build();
    }
}