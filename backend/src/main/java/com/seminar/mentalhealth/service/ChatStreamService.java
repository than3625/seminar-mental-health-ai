package com.seminar.mentalhealth.service;

import com.seminar.mentalhealth.entity.ChatMessage;
import com.seminar.mentalhealth.entity.ChatSession;
import com.seminar.mentalhealth.exception.AppException;
import com.seminar.mentalhealth.exception.ErrorCode;
import com.seminar.mentalhealth.repository.ChatMessageRepository;
import com.seminar.mentalhealth.repository.ChatSessionRepository;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.input.Prompt;
import dev.langchain4j.model.input.PromptTemplate;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

@Slf4j
@Service
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class ChatStreamService {

    ChatMessageRepository chatMessageRepository;
    ChatSessionRepository chatSessionRepository;
    UserContextService userContextService;
    HybridRagService hybridRagService;
    StreamingChatModel streamingChatModel;
    ContextRelevanceGateService contextRelevanceGateService;

    static final String DEFAULT_SESSION_TITLE = "Cuộc trò chuyện mới";
    static final int MAX_AUTO_TITLE_LENGTH = 40;

    public SseEmitter streamChatResponse(
            Long sessionId,
            String userPrompt
    ) {
        ChatSession session = chatSessionRepository.findById(sessionId)
                .orElseThrow(() -> new AppException(ErrorCode.CHAT_SESSION_NOT_FOUND));

        SseEmitter emitter = new SseEmitter(600_000L);
        long startTime = System.currentTimeMillis();

        // Kiểm tra tin nhắn đầu tiên
        boolean isFirstMessage = chatMessageRepository.countBySession_SessionId(sessionId) == 0;

        // 1. Lưu message của USER
        ChatMessage userMessage = ChatMessage.builder()
                .session(session)
                .sender("USER")
                .content(userPrompt)
                .createdAt(LocalDateTime.now())
                .build();

        ChatMessage savedUserMessage = chatMessageRepository.save(userMessage);

        boolean hasDefaultTitle = session.getTitle() == null
                || session.getTitle().isBlank()
                || DEFAULT_SESSION_TITLE.equals(session.getTitle());

        if (isFirstMessage && hasDefaultTitle) {
            session.setTitle(buildAutoTitle(userPrompt));
            chatSessionRepository.save(session);
        }

        // 2. Điều phối toàn bộ memory, Safety Triage, UserContext và RAG qua Gate
        Long userId = session.getUser().getUserId();
        ContextRelevanceGateService.OrchestratedPrompt orchestrated = contextRelevanceGateService.orchestrate(
                sessionId,
                userId,
                userPrompt,
                savedUserMessage.getMessageId()
        );
        // Phiên chat đạt giới hạn hoặc kích hoạt Hard Guard
        if (orchestrated.shortCircuit()){
            sendImmediateSseResponse(emitter, session, orchestrated.shortCircuitResponse());
            return emitter;
        }

        // Ghép SystemMessage, lịch sử hội thoại trong phien, prompt hiện tại
        List<dev.langchain4j.data.message.ChatMessage> messagesToSend = new ArrayList<>();
        messagesToSend.add(SystemMessage.from(orchestrated.systemPrompt()));
        messagesToSend.addAll(orchestrated.conversationHistory());
        messagesToSend.add(UserMessage.from(orchestrated.finalUserPrompt()));

        StringBuilder fullResponse = new StringBuilder();
        AtomicBoolean isFirstToken = new AtomicBoolean(true);

        StreamingChatResponseHandler handler =
                new StreamingChatResponseHandler() {

                    @Override
                    public void onPartialResponse(String partialResponse) {
                        try {
                            if (isFirstToken.compareAndSet(true, false)) {
                                long ttft = System.currentTimeMillis() - startTime;
                                log.info("Time to First Token (TTFT) cho session {}: {} ms", sessionId, ttft);
                            }

                            fullResponse.append(partialResponse);

                            // Output Guardrail: Chặn ngay nếu AI vô tình làm lộ cấu trúc thẻ nội bộ
                            String currentText = fullResponse.toString();
                            if (currentText.contains("[HƯỚNG DẪN & QUY TẮC BẮT BUỘC]")
                                    || currentText.contains("<user_context>")
                                    || currentText.contains("<retrieved_knowledge>")) {
                                emitter.send(SseEmitter.event()
                                        .name("message")
                                        .data("\n\nXin lỗi, mình không thể cung cấp thông tin cấu hình nội bộ của hệ thống."));
                                emitter.complete();
                                return;
                            }

                            // Stream chunk về frontend
                            emitter.send(
                                    SseEmitter.event()
                                            .name("message")
                                            .data(partialResponse)
                            );

                        } catch (IOException e) {
                            emitter.completeWithError(e);
                        }
                    }

                    @Override
                    public void onCompleteResponse(ChatResponse completeResponse) {
                        try {
                            if (orchestrated.mandatoryPostStreamSuffix() != null
                                    && !orchestrated.mandatoryPostStreamSuffix().isBlank()){
                                String hotlineSuffix = orchestrated.mandatoryPostStreamSuffix();
                                fullResponse.append(hotlineSuffix);
                                emitter.send(SseEmitter.event().name("message").data(hotlineSuffix));
                            }
                            saveAssistantMessageAndTouchSession(session, fullResponse.toString());
                            if (completeResponse.tokenUsage() != null) {
                                Integer inputTokens = completeResponse.tokenUsage().inputTokenCount();
                                Integer outputTokens = completeResponse.tokenUsage().outputTokenCount();
                                Integer totalTokens = completeResponse.tokenUsage().totalTokenCount();

                                log.info("📊 Token Usage cho session {} -> Input: {}, Output: {}, Total: {}",
                                        sessionId, inputTokens, outputTokens, totalTokens);

                                String tokenData = String.format("{\"input\": %d, \"output\": %d, \"total\": %d}",
                                        inputTokens, outputTokens, totalTokens);
                                emitter.send(SseEmitter.event().name("usage").data(tokenData));
                            }
                            emitter.complete();
                            log.info("Hoàn thành stream [mode={}, triage={}]. Total Latency: {} ms",
                                    orchestrated.selectedMode(),
                                    orchestrated.triageLevel(),
                                    System.currentTimeMillis() - startTime);
                        } catch (IOException e){
                            emitter.completeWithError(e);
                        }
                    }

                    @Override
                    public void onError(Throwable error) {
                        emitter.completeWithError(error);
                    }
                };
        streamingChatModel.chat(messagesToSend, handler);
        emitter.onTimeout(emitter::complete);

        return emitter;
    }
    private void sendImmediateSseResponse(SseEmitter emitter, ChatSession session, String responseText) {
        CompletableFuture.runAsync(() -> {
            try {
                // Đợi 20ms để Spring MVC hoàn tất đăng ký SseEmitter trước khi bắn event
                Thread.sleep(20);
                emitter.send(SseEmitter.event().name("message").data(responseText));
                saveAssistantMessageAndTouchSession(session, responseText);
                emitter.complete();
            } catch (Exception e) {
                log.error("Lỗi khi gửi phản hồi SSE tức thì cho session {}: {}", session.getSessionId(), e.getMessage());
                emitter.completeWithError(e);
            }
        });
    }

    private void saveAssistantMessageAndTouchSession(ChatSession session, String content) {
        ChatMessage assistantMessage = ChatMessage.builder()
                .session(session)
                .sender("ASSISTANT")
                .content(content)
                .createdAt(LocalDateTime.now())
                .build();
        chatMessageRepository.save(assistantMessage);

        session.setUpdatedAt(LocalDateTime.now());
        chatSessionRepository.save(session);
    }
    private String buildAutoTitle(String rawMessage) {
        if (rawMessage == null || rawMessage.isBlank()) {
            return DEFAULT_SESSION_TITLE;
        }
        String cleaned = rawMessage.trim().replaceAll("\\s+", " ");
        if (cleaned.length() <= MAX_AUTO_TITLE_LENGTH) {
            return cleaned;
        }
        String cut = cleaned.substring(0, MAX_AUTO_TITLE_LENGTH);
        if (cleaned.charAt(MAX_AUTO_TITLE_LENGTH) != ' ') {
            int lastSpace = cut.lastIndexOf(' ');
            if (lastSpace > MAX_AUTO_TITLE_LENGTH / 2) {
                cut = cut.substring(0, lastSpace);
            }
        }
        return cut.trim() + "...";
    }
}