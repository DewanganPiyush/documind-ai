package com.documind.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.documind.document.Document;
import com.documind.document.DocumentRepository;
import com.documind.ingestion.PdfExtractionException.Reason;
import com.documind.support.AbstractIntegrationTest;
import com.documind.support.TestUsers;
import com.documind.support.TestUsers.LoggedInUser;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.UUID;
import java.util.stream.Stream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.json.JsonMapper;

/**
 * Integration tests verifying the Spring-wired {@link PdfTextExtractor} reading PDFs uploaded through
 * {@code POST /api/v1/documents/upload} via {@code FileStorageService} in isolated temporary storage.
 */
@AutoConfigureMockMvc
class PdfTextExtractorIT extends AbstractIntegrationTest {

    private static final String LIBERATION_SANS = "/org/apache/pdfbox/resources/ttf/LiberationSans-Regular.ttf";
    private static Path testStorageRoot;

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper jsonMapper;

    @Autowired
    DocumentRepository documents;

    @Autowired
    PdfTextExtractor extractor;

    private TestUsers testUsers;

    @DynamicPropertySource
    static void storageProperties(DynamicPropertyRegistry registry) throws IOException {
        testStorageRoot = Files.createTempDirectory("documind-extract-it-");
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
    void extractsUploadedMultiPageUnicodePdfThroughFileStorageService() throws Exception {
        LoggedInUser user = testUsers.registerAndLogin();
        String uniqueMarker = "Marker-" + UUID.randomUUID();
        byte[] pdfBytes = createUnicodeMultiPagePdf(
                "Page one Café €25 " + uniqueMarker,
                "Page two résumé naïve " + uniqueMarker);

        String storageKey = uploadAndGetStorageKey(user, "unicode.pdf", pdfBytes);

        ExtractedDocument extracted = extractor.extract(storageKey);

        assertThat(extracted.pageCount()).isEqualTo(2);
        assertThat(extracted.pages().get(0).pageNumber()).isEqualTo(1);
        assertThat(extracted.pages().get(0).text()).contains("Café", "€25", uniqueMarker);
        assertThat(extracted.pages().get(1).pageNumber()).isEqualTo(2);
        assertThat(extracted.pages().get(1).text()).contains("résumé", "naïve", uniqueMarker);
    }

    @Test
    void rejectsUploadedEncryptedPdfWithEncryptedReason() throws Exception {
        LoggedInUser user = testUsers.registerAndLogin();
        String storageKey = uploadAndGetStorageKey(user, "locked.pdf", createEncryptedPdf());

        assertThatThrownBy(() -> extractor.extract(storageKey))
                .isInstanceOf(PdfExtractionException.class)
                .extracting(ex -> ((PdfExtractionException) ex).reason())
                .isEqualTo(Reason.ENCRYPTED);
    }

    @Test
    void rejectsUploadedBlankPdfWithNoExtractableTextReason() throws Exception {
        LoggedInUser user = testUsers.registerAndLogin();
        String storageKey = uploadAndGetStorageKey(user, "blank.pdf", createBlankPdf());

        assertThatThrownBy(() -> extractor.extract(storageKey))
                .isInstanceOf(PdfExtractionException.class)
                .extracting(ex -> ((PdfExtractionException) ex).reason())
                .isEqualTo(Reason.NO_EXTRACTABLE_TEXT);
    }

    private String uploadAndGetStorageKey(LoggedInUser user, String filename, byte[] bytes) throws Exception {
        MvcResult result = mvc.perform(multipart("/api/v1/documents/upload")
                        .file(new MockMultipartFile("file", filename, "application/pdf", bytes))
                        .header("Authorization", user.bearer()))
                .andExpect(status().isAccepted())
                .andReturn();
        UUID docId = UUID.fromString(jsonMapper.readTree(result.getResponse().getContentAsString()).get("id").asString());
        Document saved = documents.findByIdAndUserId(docId, UUID.fromString(user.id())).orElseThrow();
        return saved.getStorageKey();
    }

    private static byte[] createUnicodeMultiPagePdf(String page1, String page2) throws IOException {
        try (PDDocument doc = new PDDocument();
                InputStream fontStream = PdfTextExtractorIT.class.getResourceAsStream(LIBERATION_SANS);
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            assertThat(fontStream).isNotNull();
            PDType0Font font = PDType0Font.load(doc, fontStream);
            for (String text : new String[]{page1, page2}) {
                PDPage page = new PDPage();
                doc.addPage(page);
                try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                    cs.beginText();
                    cs.setFont(font, 12);
                    cs.newLineAtOffset(50, 700);
                    cs.showText(text);
                    cs.endText();
                }
            }
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] createEncryptedPdf() throws IOException {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.beginText();
                cs.setFont(font, 12);
                cs.newLineAtOffset(50, 700);
                cs.showText("Secret " + UUID.randomUUID());
                cs.endText();
            }
            StandardProtectionPolicy policy =
                    new StandardProtectionPolicy("owner-pw", "user-pw", new AccessPermission());
            policy.setEncryptionKeyLength(128);
            doc.protect(policy);
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] createBlankPdf() throws IOException {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            // Make each blank fixture unique so upload deduplication never collides across runs
            doc.getDocumentInformation().setTitle("blank-" + UUID.randomUUID());
            doc.save(out);
            return out.toByteArray();
        }
    }
}
