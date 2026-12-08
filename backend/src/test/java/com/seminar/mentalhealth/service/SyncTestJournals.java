package com.seminar.mentalhealth.service;

import com.seminar.mentalhealth.entity.Journal;
import com.seminar.mentalhealth.repository.JournalRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@SpringBootTest
class SyncTestJournals {

    @Autowired
    private JournalRepository journalRepository;

    @Autowired
    private JournalEmbeddingService journalEmbeddingService;

    @Autowired
    private UserContextService userContextService;

    @Test
    @Transactional // Giữ phiên Hibernate mở để đọc được moodRecord và user (FetchType.LAZY)
    void syncAndPreviewUserContext() {
        Long testUserId = 2L; // Đổi thành user_id bà đã insert trong script SQL

        // Bước 1: Lấy 5 bài journal vừa insert bằng SQL và đồng bộ sang bảng user_journal_embeddings
        List<Journal> journals = journalRepository.findByMoodRecord_User_UserIdOrderByCreatedAtDesc(testUserId);
        System.out.println("Tìm thấy " + journals.size() + " bài nhật ký trong DB. Đang đồng bộ sang pgvector...");

        for (Journal journal : journals) {
            journalEmbeddingService.upsertJournalEmbedding(journal);
        }

        // Bước 2: Chạy thử hàm lấy context với Prompt 1 của Persona 1 để kiểm tra kết quả ngay
        String samplePrompt = "Hôm nay mình lại thấy khó thở và bồn chồn quá.";
        String contextResult = userContextService.buildRecentUserContext(999L, testUserId, samplePrompt);

        System.out.println("\n================ KẾT QUẢ CONTEXT TRẢ VỀ ================");
        System.out.println(contextResult);
        System.out.println("========================================================");
    }
}