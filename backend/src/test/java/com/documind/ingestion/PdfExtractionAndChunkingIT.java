package com.documind.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.documind.document.Document;
import com.documind.document.DocumentRepository;
import com.documind.support.AbstractIntegrationTest;
import com.documind.support.TestUsers;
import com.documind.support.TestUsers.LoggedInUser;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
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
 * End-to-end integration test chaining upload -> {@link PdfTextExtractor} -> {@link TextChunker}
 * using the Spring-wired {@link ChunkingProperties} (1000/200) and isolated temporary storage.
 */
@AutoConfigureMockMvc
class PdfExtractionAndChunkingIT extends AbstractIntegrationTest {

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

    @Autowired
    TextChunker chunker;

    private TestUsers testUsers;

    @DynamicPropertySource
    static void storageProperties(DynamicPropertyRegistry registry) throws IOException {
        testStorageRoot = Files.createTempDirectory("documind-chunk-it-");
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
    void extractsCleansAndChunksUploadedMultiPagePdfWithAccuratePageReferences() throws Exception {
        LoggedInUser user = testUsers.registerAndLogin();
        String marker = "DocMarker-" + UUID.randomUUID();
        byte[] pdfBytes = createFourPagePdf(marker);

        MvcResult uploadResult = mvc.perform(multipart("/api/v1/documents/upload")
                        .file(new MockMultipartFile("file", "handbook.pdf", "application/pdf", pdfBytes))
                        .header("Authorization", user.bearer()))
                .andExpect(status().isAccepted())
                .andReturn();
        UUID docId = UUID.fromString(
                jsonMapper.readTree(uploadResult.getResponse().getContentAsString()).get("id").asString());
        Document saved = documents.findByIdAndUserId(docId, UUID.fromString(user.id())).orElseThrow();

        ExtractedDocument extracted = extractor.extract(saved.getStorageKey());
        List<TextChunk> chunks = chunker.chunk(extracted);

        assertThat(extracted.pageCount()).isEqualTo(4);
        assertThat(chunks.size()).isGreaterThanOrEqualTo(2);

        for (int i = 0; i < chunks.size(); i++) {
            TextChunk chunk = chunks.get(i);
            assertThat(chunk.chunkIndex()).isEqualTo(i);
            assertThat(chunk.charCount()).isEqualTo(chunk.content().length()).isLessThanOrEqualTo(1000);
            assertThat(chunk.content()).doesNotContain("\u0000");
            assertThat(chunk.pageStart()).isIn(1, 3, 4);
            assertThat(chunk.pageEnd()).isIn(1, 3, 4);
            assertThat(chunk.pageEnd()).isGreaterThanOrEqualTo(chunk.pageStart());
        }

        // Page 1 content is dehyphenated and preserves Unicode
        assertThat(chunks.get(0).content()).contains("employee", "Café", "€25", marker);
        assertThat(chunks.get(0).pageStart()).isEqualTo(1);
        // Final chunk references page 4 (blank page 2 never causes off-by-one renumbering)
        assertThat(chunks.get(chunks.size() - 1).pageEnd()).isEqualTo(4);
        assertThat(chunks.get(chunks.size() - 1).content()).contains("PAGE_FOUR_END");
    }

    private static byte[] createFourPagePdf(String marker) throws IOException {
        try (PDDocument doc = new PDDocument();
                InputStream fontStream = PdfExtractionAndChunkingIT.class.getResourceAsStream(LIBERATION_SANS);
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            assertThat(fontStream).isNotNull();
            PDType0Font font = PDType0Font.load(doc, fontStream);

            // Page 1: cross-line hyphenation + Unicode
            writeLines(doc, font, List.of(
                    "Annual Leave Policy Café €25 " + marker,
                    "Every full-time employ-",
                    "ee receives paid annual leave each year."));

            // Page 2: intentionally blank
            doc.addPage(new PDPage());

            // Page 3: long multi-paragraph policy section (~950+ chars)
            String p3Line = "Travel expense reimbursement requires itemized receipts submitted within thirty days. ";
            writeLines(doc, font, List.of(
                    p3Line, p3Line, p3Line, p3Line, p3Line, p3Line,
                    p3Line, p3Line, p3Line, p3Line, p3Line, p3Line));

            // Page 4: conclusion
            String p4Line = "Additional guidance on remote work stipends and equipment budgets applies globally. ";
            writeLines(doc, font, List.of(
                    p4Line, p4Line, p4Line, p4Line, p4Line,
                    "Conclusion marker: PAGE_FOUR_END " + marker));

            doc.save(out);
            return out.toByteArray();
        }
    }

    private static void writeLines(PDDocument doc, PDType0Font font, List<String> lines) throws IOException {
        PDPage page = new PDPage();
        doc.addPage(page);
        try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
            cs.beginText();
            cs.setFont(font, 11);
            cs.setLeading(14.5f);
            cs.newLineAtOffset(40, 740);
            for (String line : lines) {
                cs.showText(line);
                cs.newLine();
            }
            cs.endText();
        }
    }
}
