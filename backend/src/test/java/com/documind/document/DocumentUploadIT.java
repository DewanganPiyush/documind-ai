package com.documind.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.documind.support.AbstractIntegrationTest;
import com.documind.support.TestUsers;
import com.documind.support.TestUsers.LoggedInUser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** End-to-end integration tests for {@code POST /api/v1/documents/upload} using isolated temp storage. */
@AutoConfigureMockMvc
class DocumentUploadIT extends AbstractIntegrationTest {

    private static Path testStorageRoot;

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper jsonMapper;

    @Autowired
    DocumentRepository documents;

    private TestUsers testUsers;

    @DynamicPropertySource
    static void storageProperties(DynamicPropertyRegistry registry) throws IOException {
        testStorageRoot = Files.createTempDirectory("documind-upload-it-");
        registry.add("documind.storage.path", () -> testStorageRoot.toString());
    }

    @AfterAll
    static void cleanupStorage() throws IOException {
        if (testStorageRoot != null && Files.exists(testStorageRoot)) {
            try (Stream<Path> paths = Files.walk(testStorageRoot)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException ignored) {
                        // Best-effort cleanup on test exit
                    }
                });
            }
        }
    }

    @BeforeEach
    void setUp() {
        testUsers = new TestUsers(mvc, jsonMapper);
    }

    @Test
    void validPdfUploadReturns202StoresFileAndOmitsInternalStorageFields() throws Exception {
        LoggedInUser user = testUsers.registerAndLogin();
        byte[] pdfBytes = uniquePdf("valid");

        MvcResult result = mvc.perform(multipart("/api/v1/documents/upload")
                        .file(new MockMultipartFile("file", "employee-policy.pdf", "application/pdf", pdfBytes))
                        .header("Authorization", user.bearer()))
                .andExpect(status().isAccepted())
                .andExpect(header().exists("Location"))
                .andExpect(header().exists("X-Trace-Id"))
                .andExpect(jsonPath("$.originalFilename").value("employee-policy.pdf"))
                .andExpect(jsonPath("$.sizeBytes").value(pdfBytes.length))
                .andExpect(jsonPath("$.status").value("UPLOADED"))
                .andExpect(jsonPath("$.storageKey").doesNotExist())
                .andReturn();

        String body = result.getResponse().getContentAsString();
        assertThat(body).doesNotContain(testStorageRoot.toString(), "storageKey");

        JsonNode json = jsonMapper.readTree(body);
        UUID docId = UUID.fromString(json.get("id").asString());
        assertThat(result.getResponse().getHeader("Location")).isEqualTo("/api/v1/documents/" + docId);

        Document saved = documents.findByIdAndUserId(docId, UUID.fromString(user.id())).orElseThrow();
        assertThat(testStorageRoot.resolve("files").resolve(saved.getStorageKey())).exists();
        assertThat(saved.getStorageKey()).matches("[0-9a-f-]{36}\\.pdf");
        assertThat(saved.getStorageKey()).doesNotContain("employee-policy");
    }

    @Test
    void rejectsEmptyFileAndMissingFilePart() throws Exception {
        LoggedInUser user = testUsers.registerAndLogin();

        mvc.perform(multipart("/api/v1/documents/upload")
                        .file(new MockMultipartFile("file", "empty.pdf", "application/pdf", new byte[0]))
                        .header("Authorization", user.bearer()))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errorCode").value("INVALID_FILE"));

        mvc.perform(multipart("/api/v1/documents/upload")
                        .header("Authorization", user.bearer()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_FILE"));
    }

    @Test
    void rejectsNonPdfBytesWithPdfExtensionAndWrongContentType() throws Exception {
        LoggedInUser user = testUsers.registerAndLogin();

        mvc.perform(multipart("/api/v1/documents/upload")
                        .file(new MockMultipartFile("file", "fake.pdf", "application/pdf",
                                "definitely not a pdf".getBytes(StandardCharsets.UTF_8)))
                        .header("Authorization", user.bearer()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_FILE"));

        mvc.perform(multipart("/api/v1/documents/upload")
                        .file(new MockMultipartFile("file", "real.pdf", "text/plain", uniquePdf("wrong-ct")))
                        .header("Authorization", user.bearer()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_FILE"));
    }

    @Test
    void rejectsOversizedFileAndAcceptsValidPdfNearLimit() throws Exception {
        LoggedInUser user = testUsers.registerAndLogin();
        int twentyMb = 20 * 1024 * 1024;

        byte[] oversized = new byte[twentyMb + 1];
        System.arraycopy("%PDF-1.7\n".getBytes(StandardCharsets.US_ASCII), 0, oversized, 0, 9);
        mvc.perform(multipart("/api/v1/documents/upload")
                        .file(new MockMultipartFile("file", "too-big.pdf", "application/pdf", oversized))
                        .header("Authorization", user.bearer()))
                .andExpect(status().isContentTooLarge())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errorCode").value("FILE_TOO_LARGE"));

        byte[] nearLimit = new byte[19 * 1024 * 1024 + 512 * 1024];
        System.arraycopy(uniquePdf("near-limit"), 0, nearLimit, 0, 48);
        MvcResult ok = mvc.perform(multipart("/api/v1/documents/upload")
                        .file(new MockMultipartFile("file", "near-limit.pdf", "application/pdf", nearLimit))
                        .header("Authorization", user.bearer()))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.sizeBytes").value(nearLimit.length))
                .andReturn();

        UUID docId = UUID.fromString(jsonMapper.readTree(ok.getResponse().getContentAsString()).get("id").asString());
        UUID userId = UUID.fromString(user.id());
        // Wait for the async worker to release the 19.5 MB file before deleting it (Windows file locking).
        long deadline = System.nanoTime() + java.time.Duration.ofSeconds(10).toNanos();
        Document saved = documents.findByIdAndUserId(docId, userId).orElseThrow();
        while (System.nanoTime() < deadline
                && saved.getStatus() != DocumentStatus.COMPLETED
                && saved.getStatus() != DocumentStatus.FAILED) {
            Thread.sleep(25);
            saved = documents.findByIdAndUserId(docId, userId).orElseThrow();
        }
        Files.deleteIfExists(testStorageRoot.resolve("files").resolve(saved.getStorageKey()));
    }

    @Test
    void detectsDuplicatePerUserWhileAllowingSamePdfForAnotherUser() throws Exception {
        LoggedInUser userA = testUsers.registerAndLogin();
        LoggedInUser userB = testUsers.registerAndLogin();
        byte[] sharedPdf = uniquePdf("shared");

        MvcResult first = mvc.perform(multipart("/api/v1/documents/upload")
                        .file(new MockMultipartFile("file", "shared.pdf", "application/pdf", sharedPdf))
                        .header("Authorization", userA.bearer()))
                .andExpect(status().isAccepted())
                .andReturn();
        String firstId = jsonMapper.readTree(first.getResponse().getContentAsString()).get("id").asString();

        long filesBeforeDup = countFiles();
        mvc.perform(multipart("/api/v1/documents/upload")
                        .file(new MockMultipartFile("file", "shared-again.pdf", "application/pdf", sharedPdf))
                        .header("Authorization", userA.bearer()))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errorCode").value("DUPLICATE_DOCUMENT"))
                .andExpect(jsonPath("$.existingDocumentId").value(firstId));
        assertThat(countFiles()).isEqualTo(filesBeforeDup);

        MvcResult otherUser = mvc.perform(multipart("/api/v1/documents/upload")
                        .file(new MockMultipartFile("file", "shared.pdf", "application/pdf", sharedPdf))
                        .header("Authorization", userB.bearer()))
                .andExpect(status().isAccepted())
                .andReturn();
        String otherId = jsonMapper.readTree(otherUser.getResponse().getContentAsString()).get("id").asString();
        assertThat(otherId).isNotEqualTo(firstId);
        assertThat(documents.findByIdAndUserId(UUID.fromString(firstId), UUID.fromString(userB.id()))).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"../../etc/passwd.pdf", "..\\evil.pdf", "subdir/file.pdf"})
    void rejectsPathTraversalFilenames(String filename) throws Exception {
        LoggedInUser user = testUsers.registerAndLogin();

        mvc.perform(multipart("/api/v1/documents/upload")
                        .file(new MockMultipartFile("file", filename, "application/pdf", uniquePdf("traversal")))
                        .header("Authorization", user.bearer()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_FILE"));
    }

    @Test
    void requiresAuthenticationAndIgnoresSpoofedUserIdParameter() throws Exception {
        mvc.perform(multipart("/api/v1/documents/upload")
                        .file(new MockMultipartFile("file", "anon.pdf", "application/pdf", uniquePdf("anon"))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("AUTHENTICATION_REQUIRED"));

        LoggedInUser userA = testUsers.registerAndLogin();
        LoggedInUser userB = testUsers.registerAndLogin();

        MvcResult result = mvc.perform(multipart("/api/v1/documents/upload")
                        .file(new MockMultipartFile("file", "owned.pdf", "application/pdf", uniquePdf("owned")))
                        .param("userId", userB.id())
                        .header("Authorization", userA.bearer()))
                .andExpect(status().isAccepted())
                .andReturn();
        UUID docId = UUID.fromString(jsonMapper.readTree(result.getResponse().getContentAsString()).get("id").asString());
        assertThat(documents.findByIdAndUserId(docId, UUID.fromString(userA.id()))).isPresent();
        assertThat(documents.findByIdAndUserId(docId, UUID.fromString(userB.id()))).isEmpty();
    }

    private long countFiles() throws IOException {
        Path filesDir = testStorageRoot.resolve("files");
        if (!Files.exists(filesDir)) {
            return 0;
        }
        try (Stream<Path> stream = Files.list(filesDir)) {
            return stream.count();
        }
    }

    private static byte[] uniquePdf(String label) {
        return ("%PDF-1.7\n" + label + "-" + UUID.randomUUID() + "\n%%EOF\n")
                .getBytes(StandardCharsets.US_ASCII);
    }
}
