package com.documind.dashboard;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.documind.chat.Conversation;
import com.documind.chat.ConversationRepository;
import com.documind.document.Document;
import com.documind.document.DocumentRepository;
import com.documind.document.DocumentStatus;
import com.documind.rag.ActiveEmbeddingProfile;
import com.documind.support.AbstractIntegrationTest;
import com.documind.support.TestUsers;
import com.documind.support.TestUsers.LoggedInUser;
import com.documind.user.UserRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

/** End-to-end PostgreSQL integration tests for {@code GET /api/v1/dashboard/summary}. */
@AutoConfigureMockMvc
class DashboardControllerIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper jsonMapper;

    @Autowired
    UserRepository users;

    @Autowired
    DocumentRepository documents;

    @Autowired
    ConversationRepository conversations;

    @Autowired
    ActiveEmbeddingProfile activeProfile;

    @Autowired
    JdbcTemplate jdbc;

    private TestUsers testUsers;
    private final List<UUID> createdUserIds = new ArrayList<>();

    @BeforeEach
    void setUp() {
        testUsers = new TestUsers(mvc, jsonMapper);
    }

    @AfterEach
    void tearDown() {
        for (UUID userId : createdUserIds) {
            users.deleteById(userId);
        }
        createdUserIds.clear();
    }

    @Test
    void returnsZeroCountsAndEmptyRecentListForNewUser() throws Exception {
        LoggedInUser user = registerTrackedUser();

        mvc.perform(get("/api/v1/dashboard/summary").header("Authorization", user.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalDocuments").value(0))
                .andExpect(jsonPath("$.completedDocuments").value(0))
                .andExpect(jsonPath("$.processingDocuments").value(0))
                .andExpect(jsonPath("$.failedDocuments").value(0))
                .andExpect(jsonPath("$.totalConversations").value(0))
                .andExpect(jsonPath("$.recentConversations").isEmpty());
    }

    @Test
    void aggregatesCountsAcrossStatusesWithIsolationAndTopFiveRecentConversations() throws Exception {
        LoggedInUser userA = registerTrackedUser();
        LoggedInUser userB = registerTrackedUser();
        UUID idA = UUID.fromString(userA.id());
        UUID idB = UUID.fromString(userB.id());

        Document d1 = saveDoc(idA, "handbook.pdf", DocumentStatus.COMPLETED, activeProfile.id());
        Document d2 = saveDoc(idA, "security.pdf", DocumentStatus.COMPLETED, activeProfile.id());
        saveDoc(idA, "uploaded.pdf", DocumentStatus.UPLOADED, null);
        saveDoc(idA, "processing.pdf", DocumentStatus.PROCESSING, null);
        saveDoc(idA, "failed.pdf", DocumentStatus.FAILED, null);
        // Other user's data must never appear in User A's summary.
        Document dB = saveDoc(idB, "other.pdf", DocumentStatus.COMPLETED, activeProfile.id());
        conversations.saveAndFlush(Conversation.create(idB, dB.getId(), "User B Chat", Instant.now().plusSeconds(100)));

        Instant base = Instant.parse("2026-12-24T12:00:00Z");
        conversations.saveAndFlush(Conversation.create(idA, null, "Old 1", base.plusSeconds(1)));
        conversations.saveAndFlush(Conversation.create(idA, null, "Old 2", base.plusSeconds(2)));
        conversations.saveAndFlush(Conversation.create(idA, d1.getId(), "Recent 5", base.plusSeconds(3)));
        conversations.saveAndFlush(Conversation.create(idA, null, "Recent 4", base.plusSeconds(4)));
        conversations.saveAndFlush(Conversation.create(idA, d2.getId(), "Recent 3", base.plusSeconds(5)));
        conversations.saveAndFlush(Conversation.create(idA, d1.getId(), "Recent 2", base.plusSeconds(6)));
        conversations.saveAndFlush(Conversation.create(idA, null, "Recent 1", base.plusSeconds(7)));

        mvc.perform(get("/api/v1/dashboard/summary").header("Authorization", userA.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalDocuments").value(5))
                .andExpect(jsonPath("$.completedDocuments").value(2))
                .andExpect(jsonPath("$.processingDocuments").value(2))
                .andExpect(jsonPath("$.failedDocuments").value(1))
                .andExpect(jsonPath("$.totalConversations").value(7))
                .andExpect(jsonPath("$.recentConversations.length()").value(5))
                .andExpect(jsonPath("$.recentConversations[0].title").value("Recent 1"))
                .andExpect(jsonPath("$.recentConversations[0].documentName").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.recentConversations[1].title").value("Recent 2"))
                .andExpect(jsonPath("$.recentConversations[1].documentName").value("handbook.pdf"))
                .andExpect(jsonPath("$.recentConversations[2].title").value("Recent 3"))
                .andExpect(jsonPath("$.recentConversations[2].documentName").value("security.pdf"))
                .andExpect(jsonPath("$.recentConversations[3].title").value("Recent 4"))
                .andExpect(jsonPath("$.recentConversations[4].title").value("Recent 5"))
                .andExpect(jsonPath("$.recentConversations[4].documentName").value("handbook.pdf"));
    }

    private LoggedInUser registerTrackedUser() throws Exception {
        LoggedInUser user = testUsers.registerAndLogin();
        createdUserIds.add(UUID.fromString(user.id()));
        return user;
    }

    private Document saveDoc(UUID userId, String filename, DocumentStatus status, Long profileId) {
        Document doc = documents.saveAndFlush(Document.newUploaded(
                userId, filename, UUID.randomUUID() + ".pdf", "application/pdf", 120L,
                UUID.randomUUID().toString().replace("-", "").repeat(2)));
        if (status == DocumentStatus.PROCESSING) {
            jdbc.update("""
                    UPDATE documents
                    SET status = 'PROCESSING', processing_attempt_id = ?, lease_expires_at = now() + interval '5 minutes'
                    WHERE id = ?
                    """, UUID.randomUUID(), doc.getId());
        } else {
            jdbc.update("UPDATE documents SET status = ?, embedding_profile_id = ? WHERE id = ?",
                    status.name(), profileId, doc.getId());
        }
        return doc;
    }
}
