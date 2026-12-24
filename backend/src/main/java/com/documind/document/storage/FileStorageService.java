package com.documind.document.storage;

import java.io.InputStream;
import java.util.stream.Stream;

/**
 * Storage abstraction for uploaded PDF files, intentionally independent of the local filesystem so an object
 * store (for example S3) can be plugged in later without changing upload or ingestion services.
 *
 * <p>Storage keys and staging IDs are always server-generated opaque identifiers, never derived from client
 * filenames.
 */
public interface FileStorageService {

    /**
     * Streams a PDF into temporary staging storage while validating that it is non-empty, starts with the
     * {@code %PDF-} signature, and does not exceed {@code maxBytes}, computing its SHA-256 digest in one pass.
     * Any validation or I/O failure cleans up the temporary artifact before throwing.
     */
    StagedUpload stagePdf(InputStream content, long maxBytes);

    /**
     * Promotes a staged PDF into permanent storage under an unpredictable random key and returns that key.
     */
    String promote(StagedUpload staged);

    /**
     * Idempotently removes a staged artifact if it still exists. Failures are logged and never thrown.
     */
    void discardStaged(StagedUpload staged);

    /**
     * Opens a permanently stored PDF for reading. Callers must close the returned stream.
     *
     * @throws StoredFileNotFoundException if no file exists for {@code storageKey}
     * @throws StorageException            on other I/O failures
     */
    InputStream openForRead(String storageKey);

    /**
     * Idempotently removes a permanently stored PDF.
     *
     * @return {@code true} if the file existed and was deleted, {@code false} if it was already absent
     */
    boolean deleteIfExists(String storageKey);

    /** Checks whether a permanently stored PDF exists for the given server-generated key. */
    boolean exists(String storageKey);

    /**
     * Lazily lists permanently stored PDFs. Callers must consume the returned stream inside a
     * {@code try-with-resources} block so any underlying directory handle is released.
     */
    Stream<StoredFileEntry> listStoredFiles();

    /**
     * Lazily lists staged temporary upload files. Callers must consume the returned stream inside a
     * {@code try-with-resources} block so any underlying directory handle is released.
     */
    Stream<StoredFileEntry> listStagedFiles();

    /**
     * Idempotently removes a staged temporary upload file.
     *
     * @return {@code true} if the file existed and was deleted, {@code false} if it was already absent
     */
    boolean deleteStagedIfExists(String stagingId);
}
