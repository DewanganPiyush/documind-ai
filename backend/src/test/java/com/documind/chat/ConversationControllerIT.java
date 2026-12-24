package com.documind.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.documind.document.Document;
import com.documind.document.DocumentRepository;
import com.documind.document.DocumentStatus;
import com.documind.ingestion.ChunkRepository;
import com.documind.ingestion.TextChunk;
import com.documind.rag.ActiveEmbeddingProfile;
import com.documind.rag.EmbeddingProfile;
import com.documind.rag.EmbeddingProfileRepository;
import com.documind.rag.EmbeddingService;
import com.documind.support.AbstractIntegrationTest;
import com.documind.support.FakeChatModel;
import com.documind.support.TestUsers;
import com.documind.support.TestUsers.LoggedInUser;
import com.documind.user.UserRepository;
import java.net.SocketTimeoutException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.client.ResourceAccessException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * End-to-end PostgreSQL 17 + pgvector integration tests for {@link ConversationController}, covering CRUD,
 * ownership isolation, validation, readiness and reindex gates, provider failure handling, real pgvector citation
 * persistence, abstention, microsecond timestamp ordering, and concurrent message-submission conflicts.
 */
@AutoConfigureMockMvc
class ConversationControllerIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper jsonMapper;

    @Autowired
    UserRepository users;

    @Autowired
    DocumentRepository documents;

    @Autowired
    ChunkRepository chunks;

    @Autowired
    ConversationRepository conversations;

    @Autowired
    ChatMessageRepository messages;

    @Autowired
    EmbeddingProfileRepository profiles;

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
    private final List<Long> createdProfileIds = new ArrayList<>();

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
        for (Long profileId : createdProfileIds) {
            jdbc.update("DELETE FROM embedding_profiles WHERE id = ?", profileId);
        }
        createdProfileIds.clear();
    }

    @Test
    void fullConversationLifecycleWithCitationsAutoTitleOrderingAndDeleteCascade() throws Exception {
        LoggedInUser user = registerTrackedUser();
        Document doc = saveDocument(UUID.fromString(user.id()), "handbook.pdf",
                DocumentStatus.COMPLETED, activeProfile.id());

        String question = "What is the annual leave entitlement for full-time employees?";
        float[] queryVec = embeddingService.embedQuery(question);
        String chunkText = "Full-time employees receive 24 days of annual leave per year.";
        chunks.saveAll(doc.getId(),
                List.of(new TextChunk(0, chunkText, 6, 7, chunkText.length())),
                List.of(queryVec));

        // Create scoped conversation without title -> defaults to "New Conversation".
        MvcResult createResult = mvc.perform(post("/api/v1/conversations")
                        .header("Authorization", user.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("documentId", doc.getId().toString()))))
                .andExpect(status().isCreated())
                .andExpect(header().exists("Location"))
                .andExpect(jsonPath("$.title").value(ConversationService.DEFAULT_TITLE))
                .andExpect(jsonPath("$.documentId").value(doc.getId().toString()))
                .andExpect(jsonPath("$.documentName").value("handbook.pdf"))
                .andReturn();
        UUID convId = UUID.fromString(jsonMapper.readTree(createResult.getResponse().getContentAsString())
                .get("id").asString());

        fakeChatModel.willRespond(prompt -> "Full-time staff receive 24 days of paid annual leave [1].");

        MvcResult ask1 = mvc.perform(post("/api/v1/conversations/" + convId + "/messages")
                        .header("Authorization", user.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("question", question))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.userMessage.role").value("USER"))
                .andExpect(jsonPath("$.assistantMessage.role").value("ASSISTANT"))
                .andExpect(jsonPath("$.assistantMessage.answerFound").value(true))
                .andExpect(jsonPath("$.assistantMessage.sources[0].index").value(1))
                .andExpect(jsonPath("$.assistantMessage.sources[0].documentId").value(doc.getId().toString()))
                .andExpect(jsonPath("$.assistantMessage.sources[0].documentName").value("handbook.pdf"))
                .andExpect(jsonPath("$.assistantMessage.sources[0].pageStart").value(6))
                .andExpect(jsonPath("$.assistantMessage.sources[0].pageEnd").value(7))
                .andReturn();

        JsonNode ask1Json = jsonMapper.readTree(ask1.getResponse().getContentAsString());
        Instant user1Ts = Instant.parse(ask1Json.get("userMessage").get("createdAt").asString());
        Instant assistant1Ts = Instant.parse(ask1Json.get("assistantMessage").get("createdAt").asString());
        assertThat(assistant1Ts).isAfter(user1Ts);

        // First message auto-titles conversation (truncated to 60 chars).
        String expectedTitle = ConversationService.buildAutoTitle(question);
        mvc.perform(get("/api/v1/conversations/" + convId).header("Authorization", user.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value(expectedTitle))
                .andExpect(jsonPath("$.documentName").value("handbook.pdf"));

        // Second message -> strict ordering after first pair, explicit retrieval-gate abstention (no LLM call).
        fakeChatModel.reset();
        String unrelated = "What is the capital of France in 1899?";
        jdbc.update("DELETE FROM document_chunks WHERE document_id = ?", doc.getId());
        MvcResult ask2 = mvc.perform(post("/api/v1/conversations/" + convId + "/messages")
                        .header("Authorization", user.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("question", unrelated))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.assistantMessage.answerFound").value(false))
                .andExpect(jsonPath("$.assistantMessage.sources").isEmpty())
                .andReturn();
        assertThat(fakeChatModel.recordedPrompts()).isEmpty();
        Instant user2Ts = Instant.parse(jsonMapper.readTree(ask2.getResponse().getContentAsString())
                .get("userMessage").get("createdAt").asString());
        assertThat(user2Ts).isAfter(assistant1Ts);

        // Message history returns 4 messages in chronological order with JSONB citations preserved.
        mvc.perform(get("/api/v1/conversations/" + convId + "/messages")
                        .header("Authorization", user.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(4))
                .andExpect(jsonPath("$.content[0].role").value("USER"))
                .andExpect(jsonPath("$.content[1].sources[0].pageStart").value(6))
                .andExpect(jsonPath("$.content[2].content").value(unrelated))
                .andExpect(jsonPath("$.content[3].answerFound").value(false));

        // Listing includes document name.
        mvc.perform(get("/api/v1/conversations").header("Authorization", user.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].documentName").value("handbook.pdf"));

        // Delete removes conversation and cascades messages.
        mvc.perform(delete("/api/v1/conversations/" + convId).header("Authorization", user.bearer()))
                .andExpect(status().isNoContent());
        assertThat(messages.findByConversationIdOrderByCreatedAtAscIdAsc(convId)).isEmpty();
    }

    @Test
    void enforcesCrossUserIsolationAndValidationErrors() throws Exception {
        LoggedInUser userA = registerTrackedUser();
        LoggedInUser userB = registerTrackedUser();
        Document docB = saveDocument(UUID.fromString(userB.id()), "b-doc.pdf",
                DocumentStatus.COMPLETED, activeProfile.id());

        // User A cannot create a conversation referencing User B's document.
        mvc.perform(post("/api/v1/conversations")
                        .header("Authorization", userA.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("documentId", docB.getId().toString()))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("NOT_FOUND"));

        UUID convB = createConversation(userB, "User B Chat", docB.getId());

        // User A gets 404 for every endpoint on User B's conversation.
        mvc.perform(get("/api/v1/conversations/" + convB).header("Authorization", userA.bearer()))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/conversations/" + convB + "/messages").header("Authorization", userA.bearer()))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/conversations/" + convB + "/messages")
                        .header("Authorization", userA.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("question", "Trying to read B"))))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/v1/conversations/" + convB).header("Authorization", userA.bearer()))
                .andExpect(status().isNotFound());

        // User A's list does not include User B's conversation.
        mvc.perform(get("/api/v1/conversations").header("Authorization", userA.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(0));

        // Validation errors return 400 VALIDATION_FAILED.
        mvc.perform(post("/api/v1/conversations")
                        .header("Authorization", userA.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("title", "t".repeat(201)))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"));

        UUID convA = createConversation(userA, "A Chat", null);
        for (String badQuestion : List.of("   ", "  a  ", "ab", "q".repeat(1001))) {
            mvc.perform(post("/api/v1/conversations/" + convA + "/messages")
                            .header("Authorization", userA.bearer())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(jsonMapper.writeValueAsString(Map.of("question", badQuestion))))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"));
        }
    }

    @Test
    void rejectsNotReadyAndReindexRequiredDocumentsOnCreateAndAsk() throws Exception {
        LoggedInUser user = registerTrackedUser();
        Document processingDoc = saveDocument(UUID.fromString(user.id()), "proc.pdf",
                DocumentStatus.PROCESSING, null);

        mvc.perform(post("/api/v1/conversations")
                        .header("Authorization", user.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("documentId", processingDoc.getId().toString()))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("DOCUMENT_NOT_READY"));

        EmbeddingProfile legacyProfile = profiles.findOrCreate(new EmbeddingProfile(
                null, "openai", "legacy-" + UUID.randomUUID(), null, 768,
                null, "doc-v1", null, "query-v1"));
        createdProfileIds.add(legacyProfile.id());

        Document staleDoc = saveDocument(UUID.fromString(user.id()), "stale.pdf",
                DocumentStatus.COMPLETED, legacyProfile.id());
        mvc.perform(post("/api/v1/conversations")
                        .header("Authorization", user.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("documentId", staleDoc.getId().toString()))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("DOCUMENT_REINDEX_REQUIRED"));

        // Create while active, then mark stale -> POST /messages rejects with 409 DOCUMENT_REINDEX_REQUIRED.
        Document activeDoc = saveDocument(UUID.fromString(user.id()), "active.pdf",
                DocumentStatus.COMPLETED, activeProfile.id());
        UUID convId = createConversation(user, "Active doc chat", activeDoc.getId());
        jdbc.update("UPDATE documents SET embedding_profile_id = ? WHERE id = ?",
                legacyProfile.id(), activeDoc.getId());

        mvc.perform(post("/api/v1/conversations/" + convId + "/messages")
                        .header("Authorization", user.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("question", "What is in this document?"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("DOCUMENT_REINDEX_REQUIRED"));
        assertThat(messages.findByConversationIdOrderByCreatedAtAscIdAsc(convId)).isEmpty();
    }

    @Test
    void providerTimeoutAndFailurePersistZeroMessagesAndHideInternalDetails() throws Exception {
        LoggedInUser user = registerTrackedUser();
        Document doc = saveDocument(UUID.fromString(user.id()), "doc.pdf",
                DocumentStatus.COMPLETED, activeProfile.id());
        String question = "What does the policy say about remote work?";
        String chunkText = "Remote work is permitted twice a week.";
        chunks.saveAll(doc.getId(),
                List.of(new TextChunk(0, chunkText, 2, 2, chunkText.length())),
                List.of(embeddingService.embedQuery(question)));
        UUID convId = createConversation(user, "Failure test", doc.getId());

        fakeChatModel.willThrow(new ResourceAccessException("secret-host", new SocketTimeoutException("Read timed out")));
        mvc.perform(post("/api/v1/conversations/" + convId + "/messages")
                        .header("Authorization", user.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("question", question))))
                .andExpect(status().isGatewayTimeout())
                .andExpect(jsonPath("$.errorCode").value("AI_PROVIDER_TIMEOUT"))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("secret-host"))));

        fakeChatModel.willThrow(new NonTransientAiException("bad key sk-secret-token"));
        mvc.perform(post("/api/v1/conversations/" + convId + "/messages")
                        .header("Authorization", user.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("question", question))))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.errorCode").value("AI_PROVIDER_UNAVAILABLE"))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("sk-secret-token"))));

        assertThat(messages.findByConversationIdOrderByCreatedAtAscIdAsc(convId)).isEmpty();
    }

    @Test
    void concurrentMessageSubmissionsProduceOne201One409AndOnePersistedPair() throws Exception {
        LoggedInUser user = registerTrackedUser();
        Document doc = saveDocument(UUID.fromString(user.id()), "race.pdf",
                DocumentStatus.COMPLETED, activeProfile.id());
        String question = "What is the expense reimbursement limit?";
        String chunkText = "Daily meal allowance is 60 euros.";
        chunks.saveAll(doc.getId(),
                List.of(new TextChunk(0, chunkText, 3, 3, chunkText.length())),
                List.of(embeddingService.embedQuery(question)));
        UUID convId = createConversation(user, "Race chat", doc.getId());

        CountDownLatch bothEnteredRag = new CountDownLatch(2);
        CountDownLatch releaseRag = new CountDownLatch(1);
        fakeChatModel.willRespond(prompt -> {
            bothEnteredRag.countDown();
            try {
                releaseRag.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            return "Daily meal allowance is 60 euros [1].";
        });

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<MvcResult> f1 = pool.submit(() -> performAsk(user, convId, question));
            Future<MvcResult> f2 = pool.submit(() -> performAsk(user, convId, question));

            // Proves both requests run RAG simultaneously without holding a DB lock or transaction open.
            assertThat(bothEnteredRag.await(5, TimeUnit.SECONDS)).isTrue();
            releaseRag.countDown();

            MvcResult r1 = f1.get(10, TimeUnit.SECONDS);
            MvcResult r2 = f2.get(10, TimeUnit.SECONDS);

            List<Integer> statuses = List.of(r1.getResponse().getStatus(), r2.getResponse().getStatus())
                    .stream().sorted().toList();
            assertThat(statuses).containsExactly(201, 409);

            MvcResult conflict = r1.getResponse().getStatus() == 409 ? r1 : r2;
            JsonNode errorBody = jsonMapper.readTree(conflict.getResponse().getContentAsString());
            assertThat(errorBody.get("errorCode").asString()).isEqualTo("CONVERSATION_CONFLICT");
        }

        List<ChatMessage> persisted = messages.findByConversationIdOrderByCreatedAtAscIdAsc(convId);
        assertThat(persisted).hasSize(2);
        assertThat(persisted).extracting(ChatMessage::getRole)
                .containsExactly(MessageRole.USER, MessageRole.ASSISTANT);
    }

    private MvcResult performAsk(LoggedInUser user, UUID convId, String question) throws Exception {
        return mvc.perform(post("/api/v1/conversations/" + convId + "/messages")
                        .header("Authorization", user.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("question", question))))
                .andReturn();
    }

    private UUID createConversation(LoggedInUser user, String title, UUID documentId) throws Exception {
        Map<String, Object> body = documentId == null
                ? Map.of("title", title)
                : Map.of("title", title, "documentId", documentId.toString());
        MvcResult result = mvc.perform(post("/api/v1/conversations")
                        .header("Authorization", user.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(body)))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(jsonMapper.readTree(result.getResponse().getContentAsString()).get("id").asString());
    }

    private LoggedInUser registerTrackedUser() throws Exception {
        LoggedInUser user = testUsers.registerAndLogin();
        createdUserIds.add(UUID.fromString(user.id()));
        return user;
    }

    private Document saveDocument(UUID userId, String filename, DocumentStatus status, Long profileId) {
        Document doc = documents.saveAndFlush(Document.newUploaded(
                userId, filename, UUID.randomUUID() + ".pdf", "application/pdf", 200L,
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
