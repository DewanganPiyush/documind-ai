package com.documind.document.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.documind.document.FileTooLargeException;
import com.documind.document.InvalidFileException;
import com.documind.document.StorageProperties;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class LocalFileStorageServiceTest {

    @TempDir
    Path tempDir;

    private LocalFileStorageService storage() {
        return new LocalFileStorageService(new StorageProperties(
                tempDir.toString(), Duration.ofHours(1), Duration.ofHours(1), true, 0.5));
    }

    @Test
    void stagesHashesAndPromotesValidPdfAcrossSmallReadChunks() throws Exception {
        LocalFileStorageService service = storage();
        byte[] payload = "%PDF-1.7\nHello DocuMind!\n%%EOF\n".getBytes(StandardCharsets.US_ASCII);
        String expectedHash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload));

        StagedUpload staged = service.stagePdf(new OneByteAtATimeStream(payload), 1024);

        assertThat(staged.sizeBytes()).isEqualTo(payload.length);
        assertThat(staged.sha256Hex()).isEqualTo(expectedHash);
        assertThat(tempDir.resolve("tmp").resolve(staged.stagingId())).exists();

        String storageKey = service.promote(staged);

        assertThat(storageKey).matches("[0-9a-f-]{36}\\.pdf");
        assertThat(tempDir.resolve("tmp").resolve(staged.stagingId())).doesNotExist();
        assertThat(service.exists(storageKey)).isTrue();
        try (InputStream in = service.openForRead(storageKey)) {
            assertThat(in.readAllBytes()).isEqualTo(payload);
        }

        assertThat(service.deleteIfExists(storageKey)).isTrue();
        assertThat(service.deleteIfExists(storageKey)).isFalse();
        assertThat(service.exists(storageKey)).isFalse();
    }

    @Test
    void rejectsEmptyAndNonPdfStreamsAndCleansTempFile() throws Exception {
        LocalFileStorageService service = storage();

        assertThatThrownBy(() -> service.stagePdf(new ByteArrayInputStream(new byte[0]), 1024))
                .isInstanceOf(InvalidFileException.class);
        assertThatThrownBy(() -> service.stagePdf(
                new ByteArrayInputStream(new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n'}), 1024))
                .isInstanceOf(InvalidFileException.class);
        assertThatThrownBy(() -> service.stagePdf(
                new ByteArrayInputStream("%PD".getBytes(StandardCharsets.US_ASCII)), 1024))
                .isInstanceOf(InvalidFileException.class);

        try (var stream = Files.list(tempDir.resolve("tmp"))) {
            assertThat(stream).isEmpty();
        }
    }

    @Test
    void rejectsStreamExceedingMaxBytesAndCleansTempFile() throws Exception {
        LocalFileStorageService service = storage();
        byte[] payload = "%PDF-1.7\n1234567890".getBytes(StandardCharsets.US_ASCII);

        assertThatThrownBy(() -> service.stagePdf(new ByteArrayInputStream(payload), 10))
                .isInstanceOf(FileTooLargeException.class);

        try (var stream = Files.list(tempDir.resolve("tmp"))) {
            assertThat(stream).isEmpty();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"../secret.pdf", "../../etc/passwd", "sub/file.pdf", "not-a-uuid.pdf", "a\\b.pdf"})
    void rejectsPathTraversalStorageKeys(String badKey) {
        LocalFileStorageService service = storage();

        assertThatThrownBy(() -> service.openForRead(badKey)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.deleteIfExists(badKey)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.exists(badKey)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.promote(new StagedUpload(badKey, 10, "a".repeat(64))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void openForReadThrowsStoredFileNotFoundForAbsentUuidKey() {
        LocalFileStorageService service = storage();
        String missingKey = "11111111-1111-1111-1111-111111111111.pdf";

        assertThatThrownBy(() -> service.openForRead(missingKey))
                .isInstanceOf(StoredFileNotFoundException.class)
                .hasMessageNotContaining(tempDir.toString());
    }

    @Test
    void wrapsFilesystemWriteFailureInStorageException() throws Exception {
        // Place a regular file where tmp/ directory must be created
        Files.writeString(tempDir.resolve("tmp"), "blocking-file");
        LocalFileStorageService service = storage();
        byte[] payload = "%PDF-1.7\nhello".getBytes(StandardCharsets.US_ASCII);

        assertThatThrownBy(() -> service.stagePdf(new ByteArrayInputStream(payload), 1024))
                .isInstanceOf(StorageException.class);
    }

    @Test
    void listsStoredAndStagedFilesSkippingUnexpectedEntriesAndDeletesStagedSafely() throws Exception {
        LocalFileStorageService service = storage();

        // Non-existent directories return empty streams.
        try (var stored = service.listStoredFiles(); var staged = service.listStagedFiles()) {
            assertThat(stored.toList()).isEmpty();
            assertThat(staged.toList()).isEmpty();
        }

        byte[] payload = "%PDF-1.7\nlist test\n%%EOF\n".getBytes(StandardCharsets.US_ASCII);
        StagedUpload stagedUpload = service.stagePdf(new ByteArrayInputStream(payload), 1024);
        Files.writeString(tempDir.resolve("tmp").resolve("notes.txt"), "unexpected");
        Files.createDirectories(tempDir.resolve("files"));
        Files.writeString(tempDir.resolve("files").resolve("stray.txt"), "unexpected");

        try (var staged = service.listStagedFiles()) {
            assertThat(staged.map(StoredFileEntry::key).toList()).containsExactly(stagedUpload.stagingId());
        }

        String storageKey = service.promote(stagedUpload);
        try (var stored = service.listStoredFiles()) {
            assertThat(stored.map(StoredFileEntry::key).toList()).containsExactly(storageKey);
        }

        StagedUpload tempToDelete = service.stagePdf(new ByteArrayInputStream(payload), 1024);
        assertThat(service.deleteStagedIfExists(tempToDelete.stagingId())).isTrue();
        assertThat(service.deleteStagedIfExists(tempToDelete.stagingId())).isFalse();
        assertThatThrownBy(() -> service.deleteStagedIfExists("../escape.part"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static final class OneByteAtATimeStream extends InputStream {
        private final byte[] data;
        private int pos;

        OneByteAtATimeStream(byte[] data) {
            this.data = data;
        }

        @Override
        public int read() {
            return pos < data.length ? data[pos++] & 0xFF : -1;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (pos >= data.length) {
                return -1;
            }
            b[off] = data[pos++];
            return 1;
        }
    }
}
