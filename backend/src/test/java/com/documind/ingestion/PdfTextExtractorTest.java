package com.documind.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.documind.document.UploadProperties;
import com.documind.document.storage.FileStorageService;
import com.documind.document.storage.LocalFileStorageService;
import com.documind.document.storage.StagedUpload;
import com.documind.document.storage.StorageException;
import com.documind.document.StorageProperties;
import com.documind.ingestion.PdfExtractionException.Reason;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.util.unit.DataSize;

/**
 * Unit tests for {@link PdfTextExtractor} using deterministic PDFBox 3.0.8 fixtures generated in memory.
 * Verifies zero leftover temporary files in {@code scratchRoot} after every test.
 */
class PdfTextExtractorTest {

    private static final String LIBERATION_SANS = "/org/apache/pdfbox/resources/ttf/LiberationSans-Regular.ttf";
    private static final String MISSING_KEY = "99999999-9999-9999-9999-999999999999.pdf";

    @TempDir
    Path storageRoot;

    @TempDir
    Path scratchRoot;

    private LocalFileStorageService storage;
    private PdfTextExtractor extractor;

    @BeforeEach
    void setUp() {
        storage = new LocalFileStorageService(new StorageProperties(
                storageRoot.toString(), Duration.ofHours(1), Duration.ofHours(1), true, 0.5));
        extractor = new PdfTextExtractor(storage, new UploadProperties(DataSize.ofMegabytes(20), 500), scratchRoot);
    }

    @AfterEach
    void assertScratchDirectoryIsClean() throws IOException {
        try (Stream<Path> entries = Files.list(scratchRoot)) {
            assertThat(entries).as("no temporary extraction directories may leak").isEmpty();
        }
    }

    @Test
    void extractsSinglePagePdfWithKnownText() throws IOException {
        String key = storePdf(createTextPdf(List.of("Hello DocuMind AI")));

        ExtractedDocument result = extractor.extract(key);

        assertThat(result.pageCount()).isEqualTo(1);
        assertThat(result.pages()).hasSize(1);
        assertThat(result.pages().get(0).pageNumber()).isEqualTo(1);
        assertThat(result.pages().get(0).text()).contains("Hello DocuMind AI");
    }

    @Test
    void extractsMultiPagePdfPreservingOneBasedPageNumbering() throws IOException {
        List<String> expected = List.of(
                "Alpha chapter one",
                "Beta chapter two",
                "Gamma chapter three",
                "Delta chapter four",
                "Epsilon chapter five");
        String key = storePdf(createTextPdf(expected));

        ExtractedDocument result = extractor.extract(key);

        assertThat(result.pageCount()).isEqualTo(5);
        for (int i = 0; i < expected.size(); i++) {
            ExtractedPage page = result.pages().get(i);
            assertThat(page.pageNumber()).isEqualTo(i + 1);
            assertThat(page.text()).contains(expected.get(i));
        }
    }

    @Test
    void rejectsBlankPdfWithNoExtractableText() throws IOException {
        String key = storePdf(createBlankPdf(2));

        assertThatThrownBy(() -> extractor.extract(key))
                .isInstanceOf(PdfExtractionException.class)
                .satisfies(ex -> {
                    PdfExtractionException pe = (PdfExtractionException) ex;
                    assertThat(pe.reason()).isEqualTo(Reason.NO_EXTRACTABLE_TEXT);
                    assertThat(pe.userSafeMessage())
                            .doesNotContain(storageRoot.toString(), scratchRoot.toString(), key);
                });
    }

    @Test
    void rejectsImageOnlyPdfWithNoExtractableText() throws IOException {
        String key = storePdf(createImageOnlyPdf());

        assertThatThrownBy(() -> extractor.extract(key))
                .isInstanceOf(PdfExtractionException.class)
                .extracting(ex -> ((PdfExtractionException) ex).reason())
                .isEqualTo(Reason.NO_EXTRACTABLE_TEXT);
    }

    @Test
    void rejectsCorruptPdfContentSafely() {
        byte[] corrupt = "%PDF-1.7\nthis is truncated garbage".getBytes(StandardCharsets.US_ASCII);
        String key = storePdf(corrupt);

        assertThatThrownBy(() -> extractor.extract(key))
                .isInstanceOf(PdfExtractionException.class)
                .satisfies(ex -> {
                    PdfExtractionException pe = (PdfExtractionException) ex;
                    assertThat(pe.reason()).isEqualTo(Reason.CORRUPT_OR_INVALID_PDF);
                    assertThat(pe.userSafeMessage())
                            .doesNotContain(storageRoot.toString(), scratchRoot.toString(), key);
                });
    }

    @Test
    void rejectsInvalidNonPdfContentFromStorage() {
        FileStorageService fakeStorage = mock(FileStorageService.class);
        when(fakeStorage.openForRead(MISSING_KEY))
                .thenReturn(new ByteArrayInputStream("plain text, not a pdf".getBytes(StandardCharsets.UTF_8)));
        PdfTextExtractor custom = new PdfTextExtractor(
                fakeStorage, new UploadProperties(DataSize.ofMegabytes(20), 500), scratchRoot);

        assertThatThrownBy(() -> custom.extract(MISSING_KEY))
                .isInstanceOf(PdfExtractionException.class)
                .extracting(ex -> ((PdfExtractionException) ex).reason())
                .isEqualTo(Reason.CORRUPT_OR_INVALID_PDF);
    }

    @Test
    void rejectsPasswordProtectedPdf() throws IOException {
        String key = storePdf(createEncryptedPdf("owner-pw", "user-pw", true));

        assertThatThrownBy(() -> extractor.extract(key))
                .isInstanceOf(PdfExtractionException.class)
                .extracting(ex -> ((PdfExtractionException) ex).reason())
                .isEqualTo(Reason.ENCRYPTED);
    }

    @Test
    void rejectsExtractionRestrictedPdfEvenWithEmptyUserPassword() throws IOException {
        String key = storePdf(createEncryptedPdf("owner-pw", "", false));

        assertThatThrownBy(() -> extractor.extract(key))
                .isInstanceOf(PdfExtractionException.class)
                .extracting(ex -> ((PdfExtractionException) ex).reason())
                .isEqualTo(Reason.ENCRYPTED);
    }

    @Test
    void rejectsPdfExceeding500Pages() throws IOException {
        String key = storePdf(createBlankPdf(501));

        assertThatThrownBy(() -> extractor.extract(key))
                .isInstanceOf(PdfExtractionException.class)
                .satisfies(ex -> {
                    PdfExtractionException pe = (PdfExtractionException) ex;
                    assertThat(pe.reason()).isEqualTo(Reason.TOO_MANY_PAGES);
                    assertThat(pe.userSafeMessage()).contains("500");
                });
    }

    @Test
    void rejectsMissingStoredFileWithoutExposingPaths() {
        assertThatThrownBy(() -> extractor.extract(MISSING_KEY))
                .isInstanceOf(PdfExtractionException.class)
                .satisfies(ex -> {
                    PdfExtractionException pe = (PdfExtractionException) ex;
                    assertThat(pe.reason()).isEqualTo(Reason.FILE_MISSING);
                    assertThat(pe.userSafeMessage())
                            .doesNotContain(storageRoot.toString(), scratchRoot.toString(), MISSING_KEY);
                });
    }

    @Test
    void wrapsUnexpectedStorageExceptionSafely() {
        FileStorageService failingStorage = mock(FileStorageService.class);
        when(failingStorage.openForRead(MISSING_KEY))
                .thenThrow(new StorageException("/secret/internal/disk/path", new IOException("io error")));
        PdfTextExtractor custom = new PdfTextExtractor(
                failingStorage, new UploadProperties(DataSize.ofMegabytes(20), 500), scratchRoot);

        assertThatThrownBy(() -> custom.extract(MISSING_KEY))
                .isInstanceOf(PdfExtractionException.class)
                .satisfies(ex -> {
                    PdfExtractionException pe = (PdfExtractionException) ex;
                    assertThat(pe.reason()).isEqualTo(Reason.STORAGE_ERROR);
                    assertThat(pe.userSafeMessage()).doesNotContain("/secret/internal/disk/path");
                });
    }

    @Test
    void invokesProgressCallbackEvery25Pages() throws IOException {
        String key55 = storePdf(createTextPdf(55, "Page "));
        AtomicInteger calls55 = new AtomicInteger();
        extractor.extract(key55, calls55::incrementAndGet);
        assertThat(calls55.get()).isEqualTo(2);

        String key50 = storePdf(createTextPdf(50, "Page "));
        AtomicInteger calls50 = new AtomicInteger();
        extractor.extract(key50, calls50::incrementAndGet);
        assertThat(calls50.get()).isEqualTo(2);

        String key24 = storePdf(createTextPdf(24, "Page "));
        AtomicInteger calls24 = new AtomicInteger();
        extractor.extract(key24, calls24::incrementAndGet);
        assertThat(calls24.get()).isZero();
    }

    @Test
    void propagatesProgressCallbackExceptionAndCleansTempResources() throws IOException {
        String key = storePdf(createTextPdf(30, "Page "));
        IllegalStateException leaseLost = new IllegalStateException("simulated lease lost");

        assertThatThrownBy(() -> extractor.extract(key, () -> {
            throw leaseLost;
        })).isSameAs(leaseLost);
    }

    @Test
    void extractsUnicodeContentUsingEmbeddedTrueTypeFont() throws IOException {
        String unicodeText = "Café €25 — résumé naïve — Привет";
        String key = storePdf(createUnicodePdf(unicodeText));

        ExtractedDocument result = extractor.extract(key);

        assertThat(result.pageCount()).isEqualTo(1);
        assertThat(result.pages().get(0).text()).contains("Café", "€25", "résumé", "naïve", "Привет");
    }

    @Test
    void enforcesModelInvariants() {
        assertThatThrownBy(() -> new ExtractedPage(0, "text")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ExtractedPage(1, null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new ExtractedDocument(0, List.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ExtractedDocument(2, List.of(new ExtractedPage(1, "only one"))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private String storePdf(byte[] bytes) {
        StagedUpload staged = storage.stagePdf(new ByteArrayInputStream(bytes), 20L * 1024 * 1024);
        return storage.promote(staged);
    }

    private static byte[] createTextPdf(int pageCount, String prefix) throws IOException {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (int i = 1; i <= pageCount; i++) {
                PDPage page = new PDPage();
                doc.addPage(page);
                try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                    cs.beginText();
                    cs.setFont(font, 12);
                    cs.newLineAtOffset(50, 700);
                    cs.showText(prefix + i);
                    cs.endText();
                }
            }
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] createTextPdf(List<String> lines) throws IOException {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (String line : lines) {
                PDPage page = new PDPage();
                doc.addPage(page);
                try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                    cs.beginText();
                    cs.setFont(font, 12);
                    cs.newLineAtOffset(50, 700);
                    cs.showText(line);
                    cs.endText();
                }
            }
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] createBlankPdf(int pageCount) throws IOException {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (int i = 0; i < pageCount; i++) {
                doc.addPage(new PDPage());
            }
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] createImageOnlyPdf() throws IOException {
        BufferedImage image = new BufferedImage(120, 40, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, 120, 40);
        g.setColor(Color.BLACK);
        g.drawString("Scanned", 10, 25);
        g.dispose();

        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            PDImageXObject pdImage = LosslessFactory.createFromImage(doc, image);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.drawImage(pdImage, 50, 650, 120, 40);
            }
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] createEncryptedPdf(String ownerPassword, String userPassword, boolean canExtract)
            throws IOException {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.beginText();
                cs.setFont(font, 12);
                cs.newLineAtOffset(50, 700);
                cs.showText("Protected text");
                cs.endText();
            }
            AccessPermission permission = new AccessPermission();
            permission.setCanExtractContent(canExtract);
            StandardProtectionPolicy policy = new StandardProtectionPolicy(ownerPassword, userPassword, permission);
            policy.setEncryptionKeyLength(128);
            doc.protect(policy);
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] createUnicodePdf(String text) throws IOException {
        try (PDDocument doc = new PDDocument();
                InputStream fontStream = PdfTextExtractorTest.class.getResourceAsStream(LIBERATION_SANS);
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            assertThat(fontStream).isNotNull();
            PDType0Font font = PDType0Font.load(doc, fontStream);
            PDPage page = new PDPage();
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.beginText();
                cs.setFont(font, 12);
                cs.newLineAtOffset(50, 700);
                cs.showText(text);
                cs.endText();
            }
            doc.save(out);
            return out.toByteArray();
        }
    }
}
