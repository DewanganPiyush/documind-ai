package com.documind.document.storage;

import com.documind.document.FileTooLargeException;
import com.documind.document.InvalidFileException;
import com.documind.document.StorageProperties;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Local filesystem implementation of {@link FileStorageService}.
 *
 * <p>Layout under the configured root (outside the web root):
 * <ul>
 *   <li>{@code tmp/<uuid>.part}: staged uploads being validated and hashed while streaming</li>
 *   <li>{@code files/<uuid>.pdf}: permanently stored PDFs referenced by {@code documents.storage_key}</li>
 * </ul>
 *
 * <p>Every identifier is validated against a strict UUID pattern and verified to stay inside its target
 * directory, preventing path traversal even if called directly.
 */
@Service
public class LocalFileStorageService implements FileStorageService {

    private static final Logger log = LoggerFactory.getLogger(LocalFileStorageService.class);

    private static final int BUFFER_SIZE = 8192;
    private static final byte[] PDF_SIGNATURE = {'%', 'P', 'D', 'F', '-'};
    private static final Pattern STORAGE_KEY_PATTERN = Pattern.compile("^[0-9a-fA-F-]{36}\\.pdf$");
    private static final Pattern STAGING_ID_PATTERN = Pattern.compile("^[0-9a-fA-F-]{36}\\.part$");
    private static final HexFormat HEX = HexFormat.of();

    private final Path tmpDir;
    private final Path filesDir;

    public LocalFileStorageService(StorageProperties properties) {
        Path root = Path.of(properties.path()).toAbsolutePath().normalize();
        this.tmpDir = root.resolve("tmp").normalize();
        this.filesDir = root.resolve("files").normalize();
    }

    @Override
    public StagedUpload stagePdf(InputStream content, long maxBytes) {
        Objects.requireNonNull(content, "content stream must not be null");
        if (maxBytes <= 0) {
            throw new IllegalArgumentException("maxBytes must be positive");
        }
        String stagingId = UUID.randomUUID() + ".part";
        Path tempPath = resolveSafe(tmpDir, stagingId, STAGING_ID_PATTERN, "stagingId");

        try {
            Files.createDirectories(tmpDir);
        } catch (IOException e) {
            throw new StorageException("Failed to prepare temporary upload directory", e);
        }

        MessageDigest sha256 = newSha256();
        byte[] buffer = new byte[BUFFER_SIZE];
        byte[] header = new byte[PDF_SIGNATURE.length];
        int headerRead = 0;
        boolean signatureVerified = false;
        long totalBytes = 0;

        try {
            try (OutputStream out = Files.newOutputStream(tempPath)) {
                int read;
                while ((read = content.read(buffer)) != -1) {
                    if (read == 0) {
                        continue;
                    }
                    totalBytes += read;
                    if (totalBytes > maxBytes) {
                        throw new FileTooLargeException();
                    }
                    if (!signatureVerified) {
                        int needed = PDF_SIGNATURE.length - headerRead;
                        int copy = Math.min(needed, read);
                        System.arraycopy(buffer, 0, header, headerRead, copy);
                        headerRead += copy;
                        if (headerRead == PDF_SIGNATURE.length) {
                            verifyPdfSignature(header, headerRead);
                            signatureVerified = true;
                        }
                    }
                    sha256.update(buffer, 0, read);
                    out.write(buffer, 0, read);
                }
            }
            if (totalBytes == 0) {
                throw new InvalidFileException("Uploaded file is empty");
            }
            if (!signatureVerified) {
                verifyPdfSignature(header, headerRead);
            }
            return new StagedUpload(stagingId, totalBytes, HEX.formatHex(sha256.digest()));
        } catch (InvalidFileException | FileTooLargeException e) {
            deleteQuietly(tempPath);
            throw e;
        } catch (IOException e) {
            deleteQuietly(tempPath);
            throw new StorageException("Failed to stage uploaded PDF", e);
        } catch (RuntimeException e) {
            deleteQuietly(tempPath);
            throw e;
        }
    }

    @Override
    public String promote(StagedUpload staged) {
        Objects.requireNonNull(staged, "staged upload must not be null");
        Path source = resolveSafe(tmpDir, staged.stagingId(), STAGING_ID_PATTERN, "stagingId");
        String storageKey = UUID.randomUUID() + ".pdf";
        Path target = resolveSafe(filesDir, storageKey, STORAGE_KEY_PATTERN, "storageKey");

        try {
            Files.createDirectories(filesDir);
            try {
                Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
            }
            return storageKey;
        } catch (IOException e) {
            deleteQuietly(source);
            deleteQuietly(target);
            throw new StorageException("Failed to promote staged PDF to permanent storage", e);
        }
    }

    @Override
    public void discardStaged(StagedUpload staged) {
        if (staged == null || staged.stagingId() == null) {
            return;
        }
        Path tempPath = resolveSafe(tmpDir, staged.stagingId(), STAGING_ID_PATTERN, "stagingId");
        deleteQuietly(tempPath);
    }

    @Override
    public InputStream openForRead(String storageKey) {
        Path file = resolveSafe(filesDir, storageKey, STORAGE_KEY_PATTERN, "storageKey");
        try {
            return Files.newInputStream(file);
        } catch (NoSuchFileException e) {
            throw new StoredFileNotFoundException("Stored PDF file not found", e);
        } catch (IOException e) {
            throw new StorageException("Failed to open stored PDF for reading", e);
        }
    }

    @Override
    public boolean deleteIfExists(String storageKey) {
        Path file = resolveSafe(filesDir, storageKey, STORAGE_KEY_PATTERN, "storageKey");
        try {
            return Files.deleteIfExists(file);
        } catch (IOException e) {
            throw new StorageException("Failed to delete stored PDF", e);
        }
    }

    @Override
    public boolean exists(String storageKey) {
        Path file = resolveSafe(filesDir, storageKey, STORAGE_KEY_PATTERN, "storageKey");
        return Files.exists(file);
    }

    @Override
    public Stream<StoredFileEntry> listStoredFiles() {
        return listEntries(filesDir, STORAGE_KEY_PATTERN, "stored files");
    }

    @Override
    public Stream<StoredFileEntry> listStagedFiles() {
        return listEntries(tmpDir, STAGING_ID_PATTERN, "staged files");
    }

    @Override
    public boolean deleteStagedIfExists(String stagingId) {
        Path tempPath = resolveSafe(tmpDir, stagingId, STAGING_ID_PATTERN, "stagingId");
        try {
            return Files.deleteIfExists(tempPath);
        } catch (IOException e) {
            throw new StorageException("Failed to delete staged temporary file", e);
        }
    }

    private Stream<StoredFileEntry> listEntries(Path dir, Pattern pattern, String label) {
        if (!Files.exists(dir)) {
            return Stream.empty();
        }
        try {
            Stream<Path> paths = Files.list(dir);
            return paths
                    .filter(path -> isMatchingEntry(path, pattern, label))
                    .map(path -> toEntryOrNull(path, label))
                    .filter(Objects::nonNull)
                    .onClose(paths::close);
        } catch (NoSuchFileException e) {
            return Stream.empty();
        } catch (IOException e) {
            throw new StorageException("Failed to list " + label + " directory", e);
        }
    }

    private boolean isMatchingEntry(Path path, Pattern pattern, String label) {
        String name = path.getFileName().toString();
        if (!Files.isRegularFile(path) || !pattern.matcher(name).matches()) {
            log.warn("Skipping unexpected entry in {} directory: {}", label, name);
            return false;
        }
        return true;
    }

    private StoredFileEntry toEntryOrNull(Path path, String label) {
        String name = path.getFileName().toString();
        try {
            return new StoredFileEntry(name, Files.getLastModifiedTime(path).toInstant());
        } catch (NoSuchFileException e) {
            return null;
        } catch (IOException e) {
            throw new StorageException("Failed to inspect entry in " + label + " directory", e);
        }
    }

    private static Path resolveSafe(Path baseDir, String name, Pattern pattern, String label) {
        if (name == null || !pattern.matcher(name).matches()) {
            throw new IllegalArgumentException("Invalid " + label);
        }
        Path resolved = baseDir.resolve(name).normalize();
        if (!resolved.startsWith(baseDir) || !resolved.getParent().equals(baseDir)) {
            throw new IllegalArgumentException("Resolved path escapes storage directory for " + label);
        }
        return resolved;
    }

    private static void verifyPdfSignature(byte[] header, int length) {
        if (length < PDF_SIGNATURE.length) {
            throw new InvalidFileException("Uploaded file is not a valid PDF");
        }
        for (int i = 0; i < PDF_SIGNATURE.length; i++) {
            if (header[i] != PDF_SIGNATURE[i]) {
                throw new InvalidFileException("Uploaded file is not a valid PDF");
            }
        }
    }

    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm not available", e);
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            log.warn("Failed to clean up temporary storage file {}", path.getFileName(), e);
        }
    }
}
