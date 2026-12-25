package com.documind.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.documind.support.AbstractIntegrationTest;
import com.documind.support.TestData;
import com.documind.support.TestcontainersConfiguration;
import com.documind.user.UserRepository;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.ai.ollama.OllamaEmbeddingModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Opt-in real-Ollama end-to-end smoke test executed only via {@code mvn -Pe2e verify}.
 *
 * <p>Verifies the real production vertical slice over Testcontainers PostgreSQL 17 + pgvector and local Ollama
 * (never {@code FakeChatModel} or {@code FakeEmbeddingModel}): register, login, upload 2-page PDF, async processing
 * to {@code COMPLETED}, scoped conversation, grounded Q&amp;A with valid citation, off-topic abstention, document
 * deletion, logout, and immediate {@code 401 TOKEN_REVOKED} rejection.
 */
@Tag("e2e")
@Testcontainers
@Execution(ExecutionMode.SAME_THREAD)
@AutoConfigureMockMvc
@SpringBootTest(properties = {
        "AI_CHAT_PROVIDER=ollama",
        "AI_EMBEDDING_PROVIDER=ollama",
        "documind.ai.validation.enabled=true",
        "documind.ai.health.ollama-probe-enabled=false",
        "documind.scheduling.enabled=false",
        "documind.security.jwt.secret=" + AbstractIntegrationTest.TEST_JWT_SECRET
})
class OllamaEndToEndSmokeIT {

    private static final String PASSWORD = "Str0ngE2ePassword!";
    private static final String PDF_FILENAME = "travel-policy-e2e.pdf";
    private static final String LIBERATION_SANS = "/org/apache/pdfbox/resources/ttf/LiberationSans-Regular.ttf";
    private static final Duration PROCESSING_TIMEOUT = Duration.ofMinutes(2);
    private static final Duration POLL_INTERVAL = Duration.ofMillis(500);

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse(TestcontainersConfiguration.PGVECTOR_IMAGE).asCompatibleSubstituteFor("postgres"));

    @TempDir
    static Path tempStorage;

    @DynamicPropertySource
    static void ollamaAndStorageProperties(DynamicPropertyRegistry registry) {
        String ollamaUrl = System.getenv().getOrDefault("OLLAMA_BASE_URL", "http://localhost:11434")
                .replaceAll("/+$", "");
        String embeddingModel = System.getenv().getOrDefault("OLLAMA_EMBEDDING_MODEL", "nomic-embed-text");
        String chatModel = System.getenv().getOrDefault("OLLAMA_CHAT_MODEL", "llama3.2:3b");
        verifyOllamaModelsInstalled(ollamaUrl, embeddingModel, chatModel);

        registry.add("documind.storage.path", () -> tempStorage.toString());
        registry.add("spring.ai.ollama.base-url", () -> ollamaUrl);
        registry.add("spring.ai.ollama.embedding.options.model", () -> embeddingModel);
        registry.add("documind.embedding.model", () -> embeddingModel);
        registry.add("spring.ai.ollama.chat.options.model", () -> chatModel);
    }

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper jsonMapper;

    @Autowired
    UserRepository users;

    @Autowired
    EmbeddingModel embeddingModel;

    @Autowired
    ChatModel chatModel;

    private UUID createdUserId;

    @AfterEach
    void tearDown() {
        if (createdUserId != null) {
            users.deleteById(createdUserId);
            createdUserId = null;
        }
    }

    @Test
    void realOllamaVerticalSliceCoversAuthUploadProcessingChatAbstentionDeleteAndLogout() throws Exception {
        assertThat(embeddingModel).isInstanceOf(OllamaEmbeddingModel.class);
        assertThat(chatModel).isInstanceOf(OllamaChatModel.class);

        String email = TestData.uniqueEmail();
        String accessToken = null;
        String documentId = null;
        boolean documentDeleted = false;

        try {
            // 1. Register dedicated user.
            String registerBody = mvc.perform(post("/api/v1/auth/register")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(jsonMapper.writeValueAsString(Map.of(
                                    "fullName", "E2E Smoke User",
                                    "email", email,
                                    "password", PASSWORD))))
                    .andExpect(status().isCreated())
                    .andReturn().getResponse().getContentAsString();
            createdUserId = UUID.fromString(jsonMapper.readTree(registerBody).get("id").asString());

            // 2. Log in and obtain a real JWT (never logged).
            String loginBody = mvc.perform(post("/api/v1/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(jsonMapper.writeValueAsString(Map.of(
                                    "email", email,
                                    "password", PASSWORD))))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            accessToken = jsonMapper.readTree(loginBody).get("accessToken").asString();
            String bearer = "Bearer " + accessToken;

            // 3. Upload a two-page PDF containing unmistakable policy facts.
            byte[] pdfBytes = buildTwoPageTravelPolicyPdf();
            MockMultipartFile multipartFile = new MockMultipartFile(
                    "file", PDF_FILENAME, MediaType.APPLICATION_PDF_VALUE, pdfBytes);
            String uploadBody = mvc.perform(multipart("/api/v1/documents/upload")
                            .file(multipartFile)
                            .header("Authorization", bearer))
                    .andExpect(status().isAccepted())
                    .andExpect(jsonPath("$.status").value("UPLOADED"))
                    .andReturn().getResponse().getContentAsString();
            documentId = jsonMapper.readTree(uploadBody).get("id").asString();

            // 4. Poll status until COMPLETED within bounded timeout, then verify detail counts.
            waitForDocumentCompletion(bearer, documentId);
            String detailBody = mvc.perform(get("/api/v1/documents/" + documentId)
                            .header("Authorization", bearer))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            JsonNode detail = jsonMapper.readTree(detailBody);
            assertThat(detail.get("pageCount").asInt()).isEqualTo(2);
            assertThat(detail.get("chunkCount").asInt()).isGreaterThanOrEqualTo(1);

            // 5. Create conversation scoped to the uploaded document.
            String convBody = mvc.perform(post("/api/v1/conversations")
                            .header("Authorization", bearer)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(jsonMapper.writeValueAsString(Map.of(
                                    "title", "Travel Policy E2E",
                                    "documentId", documentId))))
                    .andExpect(status().isCreated())
                    .andReturn().getResponse().getContentAsString();
            String conversationId = jsonMapper.readTree(convBody).get("id").asString();

            // 6-7. Ask grounded question and verify structural RAG invariants (avoiding brittle phrasing checks).
            String groundedBody = mvc.perform(post("/api/v1/conversations/" + conversationId + "/messages")
                            .header("Authorization", bearer)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(jsonMapper.writeValueAsString(Map.of(
                                    "question",
                                    "What is the standard daily meal allowance for domestic business travel?"))))
                    .andExpect(status().isCreated())
                    .andReturn().getResponse().getContentAsString();
            JsonNode groundedAssistant = jsonMapper.readTree(groundedBody).get("assistantMessage");
            assertThat(groundedAssistant.get("answerFound").asBoolean()).isTrue();
            assertThat(groundedAssistant.get("content").asString()).isNotBlank();
            JsonNode sources = groundedAssistant.get("sources");
            assertThat(sources).isNotEmpty();
            for (JsonNode source : sources) {
                assertThat(source.get("documentId").asString()).isEqualTo(documentId);
                assertThat(source.get("documentName").asString()).isEqualTo(PDF_FILENAME);
                assertThat(source.get("index").asInt()).isGreaterThanOrEqualTo(1);
                int pageStart = source.get("pageStart").asInt();
                int pageEnd = source.get("pageEnd").asInt();
                assertThat(pageStart).isBetween(1, 2);
                assertThat(pageEnd).isBetween(pageStart, 2);
            }

            // 8-9. Ask obviously unrelated question and verify clean abstention.
            String offTopicBody = mvc.perform(post("/api/v1/conversations/" + conversationId + "/messages")
                            .header("Authorization", bearer)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(jsonMapper.writeValueAsString(Map.of(
                                    "question",
                                    "What is the atmospheric composition of Neptune's largest moon Triton?"))))
                    .andExpect(status().isCreated())
                    .andReturn().getResponse().getContentAsString();
            JsonNode offTopicAssistant = jsonMapper.readTree(offTopicBody).get("assistantMessage");
            assertThat(offTopicAssistant.get("answerFound").asBoolean()).isFalse();
            assertThat(offTopicAssistant.get("sources")).isEmpty();

            // 10. Delete the uploaded document.
            mvc.perform(delete("/api/v1/documents/" + documentId)
                            .header("Authorization", bearer))
                    .andExpect(status().isNoContent());
            documentDeleted = true;

            // 11. Log out.
            mvc.perform(post("/api/v1/auth/logout")
                            .header("Authorization", bearer))
                    .andExpect(status().isNoContent());

            // 12. Verify the old JWT is immediately revoked.
            mvc.perform(get("/api/v1/users/me")
                            .header("Authorization", bearer))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.errorCode").value("TOKEN_REVOKED"));
        } finally {
            if (!documentDeleted && documentId != null && accessToken != null) {
                try {
                    mvc.perform(delete("/api/v1/documents/" + documentId)
                            .header("Authorization", "Bearer " + accessToken));
                } catch (Exception ignored) {
                    // Best-effort cleanup; user deletion in @AfterEach cascades remaining rows.
                }
            }
        }
    }

    private JsonNode waitForDocumentCompletion(String bearer, String documentId) throws Exception {
        Instant deadline = Instant.now().plus(PROCESSING_TIMEOUT);
        while (Instant.now().isBefore(deadline)) {
            MvcResult statusResult = mvc.perform(get("/api/v1/documents/" + documentId + "/status")
                            .header("Authorization", bearer))
                    .andExpect(status().isOk())
                    .andReturn();
            JsonNode node = jsonMapper.readTree(statusResult.getResponse().getContentAsString());
            String status = node.get("status").asString();
            if ("COMPLETED".equals(status)) {
                return node;
            }
            if ("FAILED".equals(status)) {
                String reason = node.hasNonNull("failureReason") ? node.get("failureReason").asString() : "unknown";
                throw new AssertionError("Document processing failed during E2E test: " + reason);
            }
            Thread.sleep(POLL_INTERVAL);
        }
        throw new AssertionError(
                "Document " + documentId + " did not reach COMPLETED within " + PROCESSING_TIMEOUT);
    }

    private static void verifyOllamaModelsInstalled(String ollamaUrl, String embeddingModel, String chatModel) {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        HttpRequest request = HttpRequest.newBuilder(URI.create(ollamaUrl + "/api/tags"))
                .timeout(Duration.ofSeconds(5))
                .GET()
                .build();
        HttpResponse<String> response;
        try {
            response = client.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException | InterruptedException ex) {
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException(
                    "Ollama E2E preflight failed: could not reach " + ollamaUrl + "/api/tags. "
                            + "Start Ollama before running 'mvn -Pe2e verify'.", ex);
        }
        if (response.statusCode() != 200) {
            throw new IllegalStateException(
                    "Ollama E2E preflight failed: " + ollamaUrl + "/api/tags returned HTTP "
                            + response.statusCode() + ".");
        }

        JsonNode root = JsonMapper.builder().build().readTree(response.body());
        Set<String> installed = new HashSet<>();
        JsonNode models = root.get("models");
        if (models != null && models.isArray()) {
            for (JsonNode model : models) {
                JsonNode name = model.get("name");
                if (name != null) {
                    installed.add(name.asString());
                }
            }
        }

        requireModel(installed, embeddingModel, "OLLAMA_EMBEDDING_MODEL");
        requireModel(installed, chatModel, "OLLAMA_CHAT_MODEL");
    }

    private static void requireModel(Set<String> installed, String configured, String envVar) {
        boolean found = installed.contains(configured)
                || (!configured.contains(":") && installed.contains(configured + ":latest"));
        if (!found) {
            throw new IllegalStateException(
                    "Ollama E2E preflight failed: required model '" + configured + "' (" + envVar + ") is not installed. "
                            + "Installed models: " + installed + ". Pull it manually before running 'mvn -Pe2e verify'.");
        }
    }

    private static byte[] buildTwoPageTravelPolicyPdf() throws IOException {
        try (PDDocument doc = new PDDocument();
                InputStream fontStream = OllamaEndToEndSmokeIT.class.getResourceAsStream(LIBERATION_SANS);
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            if (fontStream == null) {
                throw new IllegalStateException("Missing bundled PDFBox font: " + LIBERATION_SANS);
            }
            PDType0Font font = PDType0Font.load(doc, fontStream);

            writePage(doc, font, List.of(
                    "Acme Travel Policy - Page 1",
                    "",
                    "Domestic Business Travel Meal Allowance:",
                    "The standard daily meal allowance for domestic business travel is 75 USD per day.",
                    "Employees must keep itemized receipts for every individual meal expense above 25 USD.",
                    "Alcoholic beverages are not reimbursable under the standard domestic meal allowance."
            ));
            writePage(doc, font, List.of(
                    "Acme Travel Policy - Page 2",
                    "",
                    "Expense Submission and Lodging Rules:",
                    "All business travel expense reports must be submitted within 14 business days",
                    "after returning from the trip. Nightly hotel bookings above 250 USD require",
                    "written manager approval before the reservation is confirmed."
            ));

            doc.save(out);
            return out.toByteArray();
        }
    }

    private static void writePage(PDDocument doc, PDType0Font font, List<String> lines) throws IOException {
        PDPage page = new PDPage();
        doc.addPage(page);
        try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
            cs.beginText();
            cs.setFont(font, 11f);
            cs.setLeading(16f);
            cs.newLineAtOffset(48f, 720f);
            for (String line : lines) {
                if (!line.isEmpty()) {
                    cs.showText(line);
                }
                cs.newLine();
            }
            cs.endText();
        }
    }
}
