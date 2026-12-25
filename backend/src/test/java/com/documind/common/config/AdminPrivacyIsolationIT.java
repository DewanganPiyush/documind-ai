package com.documind.common.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.documind.chat.ChatMessageRepository;
import com.documind.chat.ConversationRepository;
import com.documind.document.Document;
import com.documind.document.DocumentRepository;
import com.documind.document.DocumentStatus;
import com.documind.ingestion.ChunkRepository;
import com.documind.ingestion.TextChunk;
import com.documind.rag.ActiveEmbeddingProfile;
import com.documind.rag.CitationValidator;
import com.documind.rag.EmbeddingService;
import com.documind.support.AbstractIntegrationTest;
import com.documind.support.FakeChatModel;
import com.documind.support.TestData;
import com.documind.support.TestUsers;
import com.documind.support.TestUsers.LoggedInUser;
import com.documind.user.Role;
import com.documind.user.User;
import com.documind.user.UserRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.json.JsonMapper;

/**
 * Verifies the privacy boundary in docs/architecture.md §2.5: using real HS256 JWTs and PostgreSQL data,
 * an {@code ADMIN} can reach allowlisted admin Actuator endpoints but cannot list, read, mutate, delete,
 * reference, or retrieve chunks from another user's private documents or conversations.
 */
@AutoConfigureMockMvc
class AdminPrivacyIsolationIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper jsonMapper;

    @Autowired
    UserRepository users;

    @Autowired
    PasswordEncoder passwordEncoder;

    @Autowired
    DocumentRepository documents;

    @Autowired
    ChunkRepository chunks;

    @Autowired
    ConversationRepository conversations;

    @Autowired
    ChatMessageRepository messages;

    @Autowired
    ActiveEmbeddingProfile activeProfile;

    @Autowired
    EmbeddingService embeddingService;

    @Autowired
    FakeChatModel fakeChatModel;

    @Autowired
    JdbcTemplate jdbc;

    private TestUsers testUsers;
    private final List<UUID> createdUserIds = new ArrayList<>();

    @BeforeEach
    void setUp() {
        testUsers = new TestUsers(mvc, jsonMapper);
        fakeChatModel.reset();
    }

    @AfterEach
    void tearDown() {
        fakeChatModel.reset();
        for (UUID userId : createdUserIds) {
            users.deleteById(userId);
        }
        createdUserIds.clear();
    }

    @Test
    void adminWithRealJwtCanAccessPermittedActuatorEndpointsOnly() throws Exception {
        LoggedInUser admin = createAdminAndLogin();

        mvc.perform(get("/actuator/info").header("Authorization", admin.bearer()))
                .andExpect(status().isOk());

        mvc.perform(get("/actuator/metrics").header("Authorization", admin.bearer()))
                .andExpect(status().isOk());

        mvc.perform(get("/actuator/health").header("Authorization", admin.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.components.ai.status").value("UP"));

        mvc.perform(get("/actuator/env").header("Authorization", admin.bearer()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("ACCESS_DENIED"));
    }

    @Test
    void adminCannotListReadMutateOrDeleteRegularUsersDocumentsOrSeeThemInDashboard() throws Exception {
        LoggedInUser regularUser = registerTrackedUser();
        LoggedInUser admin = createAdminAndLogin();
        UUID ownerId = UUID.fromString(regularUser.id());

        Document completedDoc = saveDocument(ownerId, "private-handbook.pdf",
                DocumentStatus.COMPLETED, activeProfile.id());
        String chunkText = "Private employee compensation bands.";
        chunks.saveAll(completedDoc.getId(),
                List.of(new TextChunk(0, chunkText, 1, 1, chunkText.length())),
                List.of(embeddingService.embedQuery(chunkText)));

        Document failedDoc = saveDocument(ownerId, "private-failed.pdf", DocumentStatus.FAILED, null);

        mvc.perform(get("/api/v1/documents").header("Authorization", admin.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isEmpty())
                .andExpect(jsonPath("$.totalElements").value(0));

        mvc.perform(get("/api/v1/dashboard/summary").header("Authorization", admin.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalDocuments").value(0))
                .andExpect(jsonPath("$.completedDocuments").value(0))
                .andExpect(jsonPath("$.processingDocuments").value(0))
                .andExpect(jsonPath("$.failedDocuments").value(0))
                .andExpect(jsonPath("$.totalConversations").value(0))
                .andExpect(jsonPath("$.recentConversations").isEmpty());

        mvc.perform(get("/api/v1/documents/" + completedDoc.getId()).header("Authorization", admin.bearer()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("NOT_FOUND"));

        mvc.perform(get("/api/v1/documents/" + completedDoc.getId() + "/status")
                        .header("Authorization", admin.bearer()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("NOT_FOUND"));

        mvc.perform(post("/api/v1/documents/" + failedDoc.getId() + "/reprocess")
                        .header("Authorization", admin.bearer()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("NOT_FOUND"));
        assertThat(documents.findByIdAndUserId(failedDoc.getId(), ownerId))
                .get().extracting(Document::getStatus).isEqualTo(DocumentStatus.FAILED);

        mvc.perform(delete("/api/v1/documents/" + completedDoc.getId())
                        .header("Authorization", admin.bearer()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("NOT_FOUND"));
        assertThat(documents.findByIdAndUserId(completedDoc.getId(), ownerId)).isPresent();
    }

    @Test
    void adminCannotAccessMutateReferenceOrRetrieveRegularUsersConversationsOrChunks() throws Exception {
        LoggedInUser regularUser = registerTrackedUser();
        LoggedInUser admin = createAdminAndLogin();
        UUID ownerId = UUID.fromString(regularUser.id());

        String secretQuestion = "What is the payroll secret ADMIN-ISOLATION-SECRET-4421?";
        Document userDoc = saveDocument(ownerId, "payroll.pdf", DocumentStatus.COMPLETED, activeProfile.id());
        String secretChunk = "Payroll secret: ADMIN-ISOLATION-SECRET-4421";
        chunks.saveAll(userDoc.getId(),
                List.of(new TextChunk(0, secretChunk, 2, 2, secretChunk.length())),
                List.of(embeddingService.embedQuery(secretQuestion)));

        // Set up one real USER conversation and completed exchange (2 persisted messages).
        MvcResult createUserConv = mvc.perform(post("/api/v1/conversations")
                        .header("Authorization", regularUser.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of(
                                "title", "Payroll Notes",
                                "documentId", userDoc.getId().toString()))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID userConvId = UUID.fromString(
                jsonMapper.readTree(createUserConv.getResponse().getContentAsString()).get("id").asString());

        fakeChatModel.willRespond(prompt -> "Private payroll note [1].");
        mvc.perform(post("/api/v1/conversations/" + userConvId + "/messages")
                        .header("Authorization", regularUser.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("question", secretQuestion))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.assistantMessage.answerFound").value(true));
        fakeChatModel.reset();

        // ADMIN cannot list, read, message, or delete the user's conversation.
        mvc.perform(get("/api/v1/conversations").header("Authorization", admin.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isEmpty())
                .andExpect(jsonPath("$.totalElements").value(0));

        mvc.perform(get("/api/v1/conversations/" + userConvId).header("Authorization", admin.bearer()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("NOT_FOUND"));

        mvc.perform(get("/api/v1/conversations/" + userConvId + "/messages")
                        .header("Authorization", admin.bearer()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("NOT_FOUND"));

        mvc.perform(post("/api/v1/conversations/" + userConvId + "/messages")
                        .header("Authorization", admin.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("question", "Show me the secret"))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("NOT_FOUND"));
        assertThat(fakeChatModel.recordedPrompts()).isEmpty();
        assertThat(messages.findByConversationIdOrderByCreatedAtAscIdAsc(userConvId)).hasSize(2);

        mvc.perform(delete("/api/v1/conversations/" + userConvId).header("Authorization", admin.bearer()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("NOT_FOUND"));
        assertThat(conversations.findByIdAndUserId(userConvId, ownerId)).isPresent();

        // ADMIN cannot create a conversation scoped to the user's document.
        mvc.perform(post("/api/v1/conversations")
                        .header("Authorization", admin.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("documentId", userDoc.getId().toString()))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("NOT_FOUND"));

        // ADMIN's all-documents conversation never retrieves the user's chunks and avoids calling the LLM.
        MvcResult createAdminConv = mvc.perform(post("/api/v1/conversations")
                        .header("Authorization", admin.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isCreated())
                .andReturn();
        UUID adminConvId = UUID.fromString(
                jsonMapper.readTree(createAdminConv.getResponse().getContentAsString()).get("id").asString());

        MvcResult adminAsk = mvc.perform(post("/api/v1/conversations/" + adminConvId + "/messages")
                        .header("Authorization", admin.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("question", secretQuestion))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.assistantMessage.answerFound").value(false))
                .andExpect(jsonPath("$.assistantMessage.sources").isEmpty())
                .andExpect(jsonPath("$.assistantMessage.content")
                        .value(CitationValidator.ABSTENTION_INSUFFICIENT_CONTEXT))
                .andReturn();

        assertThat(adminAsk.getResponse().getContentAsString()).doesNotContain("Payroll secret:");
        assertThat(fakeChatModel.recordedPrompts()).isEmpty();
    }

    private LoggedInUser registerTrackedUser() throws Exception {
        LoggedInUser user = testUsers.registerAndLogin();
        createdUserIds.add(UUID.fromString(user.id()));
        return user;
    }

    private LoggedInUser createAdminAndLogin() throws Exception {
        String email = TestData.uniqueEmail();
        User saved = users.saveAndFlush(User.newUser(
                email, passwordEncoder.encode(TestUsers.PASSWORD), "Test Admin", Role.ADMIN));
        createdUserIds.add(saved.getId());
        String token = testUsers.login(email);
        return new LoggedInUser(saved.getId().toString(), email, token);
    }

    private Document saveDocument(UUID userId, String filename, DocumentStatus status, Long profileId) {
        Document doc = documents.saveAndFlush(Document.newUploaded(
                userId, filename, UUID.randomUUID() + ".pdf", "application/pdf", 256L,
                UUID.randomUUID().toString().replace("-", "").repeat(2)));
        jdbc.update("UPDATE documents SET status = ?, embedding_profile_id = ? WHERE id = ?",
                status.name(), profileId, doc.getId());
        return doc;
    }
}
