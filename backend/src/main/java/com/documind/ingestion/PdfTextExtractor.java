package com.documind.ingestion;

import com.documind.document.UploadProperties;
import com.documind.document.storage.FileStorageService;
import com.documind.document.storage.StorageException;
import com.documind.document.storage.StoredFileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.io.MemoryUsageSetting;
import org.apache.pdfbox.io.RandomAccessReadBufferedFile;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.text.PDFTextStripper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Extracts raw page-by-page text from stored PDFs using Apache PDFBox 3.0.8.
 *
 * <p>Reads exclusively through {@link FileStorageService}, stages the stream to a per-extraction temporary
 * directory, configures PDFBox with temporary-file-only stream caching inside that directory, and always closes
 * all handles before deleting temporary files. No normalization, cleaning, chunking, or OCR is performed here.
 */
@Component
public class PdfTextExtractor {

    public static final int PROGRESS_BATCH_SIZE = 25;

    private static final Logger log = LoggerFactory.getLogger(PdfTextExtractor.class);

    private final FileStorageService fileStorage;
    private final UploadProperties uploadProperties;
    private final Path tempRoot;

    @Autowired
    public PdfTextExtractor(FileStorageService fileStorage, UploadProperties uploadProperties) {
        this(fileStorage, uploadProperties, Path.of(System.getProperty("java.io.tmpdir")));
    }

    PdfTextExtractor(FileStorageService fileStorage, UploadProperties uploadProperties, Path tempRoot) {
        this.fileStorage = Objects.requireNonNull(fileStorage, "fileStorage must not be null");
        this.uploadProperties = Objects.requireNonNull(uploadProperties, "uploadProperties must not be null");
        this.tempRoot = Objects.requireNonNull(tempRoot, "tempRoot must not be null");
    }

    public ExtractedDocument extract(String storageKey) {
        return extract(storageKey, null);
    }

    public ExtractedDocument extract(String storageKey, Runnable onPageBatchProgress) {
        Objects.requireNonNull(storageKey, "storageKey must not be null");

        InputStream source = openFromStorage(storageKey);
        Path workDir = null;
        try {
            workDir = createWorkDir();
            Path stagedPdf = workDir.resolve("source.pdf");
            try (InputStream sourceStream = source) {
                copyToTempFile(sourceStream, stagedPdf);
            }

            MemoryUsageSetting memorySetting = MemoryUsageSetting.setupTempFileOnly()
                    .setTempDir(workDir.toFile());

            try (RandomAccessReadBufferedFile randomAccess = openRandomAccess(stagedPdf);
                 PDDocument document = loadDocument(randomAccess, memorySetting)) {
                return extractPages(document, onPageBatchProgress);
            }
        } catch (IOException e) {
            throw PdfExtractionException.extractionFailed(e);
        } finally {
            if (workDir != null) {
                deleteRecursivelyQuietly(workDir);
            }
        }
    }

    private InputStream openFromStorage(String storageKey) {
        try {
            return fileStorage.openForRead(storageKey);
        } catch (StoredFileNotFoundException e) {
            throw PdfExtractionException.fileMissing(e);
        } catch (StorageException e) {
            throw PdfExtractionException.storageError(e);
        }
    }

    private Path createWorkDir() {
        try {
            Files.createDirectories(tempRoot);
            return Files.createTempDirectory(tempRoot, "documind-extract-");
        } catch (IOException e) {
            throw PdfExtractionException.storageError(e);
        }
    }

    private static void copyToTempFile(InputStream sourceStream, Path stagedPdf) {
        try (OutputStream out = Files.newOutputStream(stagedPdf)) {
            sourceStream.transferTo(out);
        } catch (IOException e) {
            throw PdfExtractionException.storageError(e);
        }
    }

    private static RandomAccessReadBufferedFile openRandomAccess(Path stagedPdf) {
        try {
            return new RandomAccessReadBufferedFile(stagedPdf);
        } catch (IOException e) {
            throw PdfExtractionException.corruptOrInvalid(e);
        }
    }

    private static PDDocument loadDocument(RandomAccessReadBufferedFile randomAccess,
            MemoryUsageSetting memorySetting) {
        try {
            return Loader.loadPDF(randomAccess, "", memorySetting.streamCache);
        } catch (InvalidPasswordException e) {
            throw PdfExtractionException.encrypted(e);
        } catch (IOException | RuntimeException e) {
            throw PdfExtractionException.corruptOrInvalid(e);
        }
    }

    private ExtractedDocument extractPages(PDDocument document, Runnable onPageBatchProgress) {
        if (document.isEncrypted() && !document.getCurrentAccessPermission().canExtractContent()) {
            throw PdfExtractionException.encrypted(null);
        }

        int pageCount = document.getNumberOfPages();
        if (pageCount <= 0) {
            throw PdfExtractionException.noExtractableText();
        }
        int maxPages = uploadProperties.maxPages();
        if (pageCount > maxPages) {
            throw PdfExtractionException.tooManyPages(maxPages);
        }

        PDFTextStripper stripper = new PDFTextStripper();
        stripper.setSortByPosition(true);

        List<ExtractedPage> pages = new ArrayList<>(pageCount);
        boolean hasExtractableText = false;

        for (int page = 1; page <= pageCount; page++) {
            String rawText = readPageText(document, stripper, page);
            if (!hasExtractableText && containsVisibleText(rawText)) {
                hasExtractableText = true;
            }
            pages.add(new ExtractedPage(page, rawText));

            // Invoked outside the PDFBox catch block so caller exceptions (e.g. LeaseLostException) propagate
            // untouched while try-with-resources and finally still close and delete all temp resources.
            if (page % PROGRESS_BATCH_SIZE == 0 && onPageBatchProgress != null) {
                onPageBatchProgress.run();
            }
        }

        if (!hasExtractableText) {
            throw PdfExtractionException.noExtractableText();
        }
        return new ExtractedDocument(pageCount, pages);
    }

    private static String readPageText(PDDocument document, PDFTextStripper stripper, int pageNumber) {
        try {
            stripper.setStartPage(pageNumber);
            stripper.setEndPage(pageNumber);
            String text = stripper.getText(document);
            return text == null ? "" : text;
        } catch (IOException | RuntimeException e) {
            throw PdfExtractionException.extractionFailed(e);
        }
    }

    private static boolean containsVisibleText(String text) {
        return text.codePoints().anyMatch(cp -> !Character.isWhitespace(cp) && !Character.isISOControl(cp));
    }

    private static void deleteRecursivelyQuietly(Path directory) {
        try (Stream<Path> paths = Files.walk(directory)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException e) {
                    log.warn("Failed to remove temporary extraction file {}", path.getFileName(), e);
                }
            });
        } catch (IOException e) {
            log.warn("Failed to clean up temporary extraction directory {}", directory.getFileName(), e);
        }
    }
}
