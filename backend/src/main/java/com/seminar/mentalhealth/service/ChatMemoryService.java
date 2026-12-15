package com.seminar.mentalhealth.service;

import com.seminar.mentalhealth.entity.ChatMessage;
import com.seminar.mentalhealth.repository.ChatMessageRepository;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class ChatMemoryService {

    ChatMessageRepository chatMessageRepository;

    static final int MAX_SESSION_TOKENS = 4500;
    static final int MAX_WINDOW_MESSAGES = 8;
    static final int MAX_WINDOW_TOKENS = 1200;
    static final double CHARS_PER_TOKEN_VI = 3.0;

    @Builder
    public record SessionMemoryResult(
            boolean sessionTokenLimitExceeded,
            int estimatedSessionTokens,
            String limitExceededMessage,
            List<dev.langchain4j.data.message.ChatMessage> recentConversationHistory
    ) {}

    public SessionMemoryResult loadSessionMemory(Long sessionId, Long currentSavedUserMessageId) {
        List<ChatMessage> allMessages = chatMessageRepository.findBySession_SessionIdOrderByCreatedAtAsc(sessionId);

        // Loại bỏ tin nhắn user vừa lưu ở đầu request để tránh bị lặp 2 lần trong prompt
        List<ChatMessage> priorMessages = allMessages.stream()
                .filter(m -> currentSavedUserMessageId == null || !currentSavedUserMessageId.equals(m.getMessageId()))
                .toList();

        int totalSessionTokens = priorMessages.stream()
                .mapToInt(m -> estimateTokens(m.getContent()))
                .sum();

        log.info("Session {} hiện đã tích lũy khoảng {} / {} tokens ({} tin nhắn trước đó)",
                sessionId, totalSessionTokens, MAX_SESSION_TOKENS, priorMessages.size());

        if (totalSessionTokens >= MAX_SESSION_TOKENS) {
            String notice = "Cuộc trò chuyện này đã khá dài nên mình khó có thể theo dõi trọn vẹn toàn bộ mạch cảm xúc của bạn một cách chính xác nhất. "
                    + "Bạn hãy bấm **Tạo cuộc trò chuyện mới** ở thanh bên để chúng mình tiếp tục trò chuyện mượt mà hơn nhé!";

            return SessionMemoryResult.builder()
                    .sessionTokenLimitExceeded(true)
                    .estimatedSessionTokens(totalSessionTokens)
                    .limitExceededMessage(notice)
                    .recentConversationHistory(List.of())
                    .build();
        }

        // Xây dựng cửa sổ trượt lấy tối đa 8 tin nhắn gần nhất và không vượt quá 1200 tokens
        List<dev.langchain4j.data.message.ChatMessage> windowedHistory = new ArrayList<>();
        int accumulatedWindowTokens = 0;

        for (int i = priorMessages.size() - 1; i >= 0 && windowedHistory.size() < MAX_WINDOW_MESSAGES; i--) {
            ChatMessage msg = priorMessages.get(i);
            int msgTokens = estimateTokens(msg.getContent());

            if (accumulatedWindowTokens + msgTokens > MAX_WINDOW_TOKENS) {
                break;
            }

            if ("USER".equalsIgnoreCase(msg.getSender())) {
                windowedHistory.add(UserMessage.from(msg.getContent()));
            } else if ("ASSISTANT".equalsIgnoreCase(msg.getSender())) {
                windowedHistory.add(AiMessage.from(msg.getContent()));
            }
            accumulatedWindowTokens += msgTokens;
        }

        Collections.reverse(windowedHistory);

        return SessionMemoryResult.builder()
                .sessionTokenLimitExceeded(false)
                .estimatedSessionTokens(totalSessionTokens)
                .limitExceededMessage(null)
                .recentConversationHistory(windowedHistory)
                .build();
    }

    public int estimateTokens(String text) {
        if (text == null || text.isBlank()) {
            return 0;
        }
        return (int) Math.ceil(text.length() / CHARS_PER_TOKEN_VI);
    }
}