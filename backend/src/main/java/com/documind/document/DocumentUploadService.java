package com.documind.document;

import com.documind.common.persistence.DatabaseConstraints;
import com.documind.document.UploadOutcomeVerifier.Absent;
import com.documind.document.UploadOutcomeVerifier.Committed;
import com.documind.document.UploadOutcomeVerifier.Unknown;
import com.documind.document.UploadOutcomeVerifier.VerificationResult;
import com.documind.document.UploadValidator.ValidatedUpload;
import com.documind.document.dto.DocumentUploadResponse;
import com.documind.document.storage.FileStorageService;
import com.documind.document.storage.StagedUpload;
import com.documind.document.storage.StorageException;
import com.documind.ingestion.DocumentProcessingDispatcher;
import java.io.IOException;
import java.io.InputStream;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

/**
 * Orchestrates PDF upload with strict file-before-DB consistency (docs/architecture.md, §3.6 and §3.6.1).
 *
 * <p>Intentionally NOT annotated with {@code @Transactional}: file streaming, hashing, promotion and
 * compensating deletes run outside any database transaction, and the metadata insert uses a short
 * {@link TransactionTemplate} with an explicit flush so constraint errors surface before {@code COMMIT}.
 */
@Service
public class DocumentUploadService {

    private static final Logger log = LoggerFactory.getLogger(DocumentUploadService.class);
    private static final String USER_HASH_CONSTRAINT = "uk_documents_user_hash";

    private final UploadValidator validator;
    private final UploadProperties uploadProperties;
    private final FileStorageService fileStorage;
    private final DocumentRepository documents;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate writeTx;
    private final ApplicationEventPublisher eventPublisher;
    private final UploadOutcomeVerifier outcomeVerifier;
    private final DocumentProcessingDispatcher processingDispatcher;

    public DocumentUploadService(UploadValidator validator, UploadProperties uploadProperties,
            FileStorageService fileStorage, DocumentRepository documents, JdbcTemplate jdbc,
            PlatformTransactionManager transactionManager, ApplicationEventPublisher eventPublisher,
            UploadOutcomeVerifier outcomeVerifier, DocumentProcessingDispatcher processingDispatcher) {
        this.validator = validator;
        this.uploadProperties = uploadProperties;
        this.fileStorage = fileStorage;
        this.documents = documents;
        this.jdbc = jdbc;
        this.writeTx = new TransactionTemplate(transactionManager);
        this.eventPublisher = eventPublisher;
        this.outcomeVerifier = outcomeVerifier;
        this.processingDispatcher = processingDispatcher;
    }

    public DocumentUploadResponse upload(UUID userId, MultipartFile file, String traceId) {
        ValidatedUpload validated = validator.validate(file);

        StagedUpload staged = stage(file, traceId);

        Optional<Document> existing = documents.findByUserIdAndContentHash(userId, staged.sha256Hex());
        if (existing.isPresent()) {
            fileStorage.discardStaged(staged);
            throw new DuplicateDocumentException(existing.get().getId());
        }

        String storageKey;
        try {
            storageKey = fileStorage.promote(staged);
        } catch (StorageException ex) {
            log.error("Failed to promote staged PDF for user {} (traceId={})", userId, traceId, ex);
            throw new UploadFailedException();
        }

        AtomicBoolean callbackCompleted = new AtomicBoolean(false);
        AtomicReference<PgSessionIdentity> sessionRef = new AtomicReference<>();
        try {
            Document saved = writeTx.execute(status -> {
                sessionRef.set(currentSessionIdentity());
                Document doc = Document.newUploaded(userId, validated.originalFilename(), storageKey,
                        validated.normalizedContentType(), staged.sizeBytes(), staged.sha256Hex());
                Document persisted = documents.saveAndFlush(doc);
                eventPublisher.publishEvent(new DocumentUploadedEvent(persisted.getId(), userId, traceId));
                callbackCompleted.set(true);
                return persisted;
            });
            if (saved == null) {
                compensateDelete(storageKey);
                throw new UploadFailedException();
            }
            log.info("Accepted PDF upload document={} user={} sizeBytes={}",
                    saved.getId(), userId, saved.getSizeBytes());
            return DocumentUploadResponse.from(saved);
        } catch (RuntimeException ex) {
            if (!callbackCompleted.get()) {
                return handleDefiniteFailure(userId, storageKey, staged.sha256Hex(), traceId, ex);
            }
            return handleAmbiguousCommit(userId, storageKey, sessionRef.get(), traceId, ex);
        }
    }

    private StagedUpload stage(MultipartFile file, String traceId) {
        try (InputStream in = file.getInputStream()) {
            return fileStorage.stagePdf(in, uploadProperties.maxFileSize().toBytes());
        } catch (IOException | StorageException ex) {
            log.error("Failed to stage uploaded PDF (traceId={})", traceId, ex);
            throw new UploadFailedException();
        }
    }

    private DocumentUploadResponse handleDefiniteFailure(UUID userId, String storageKey, String sha256Hex,
            String traceId, RuntimeException ex) {
        compensateDelete(storageKey);
        if (ex instanceof DataIntegrityViolationException dive
                && DatabaseConstraints.isViolationOf(dive, USER_HASH_CONSTRAINT)) {
            Optional<Document> duplicate = lookupDuplicateSafely(userId, sha256Hex);
            if (duplicate.isPresent()) {
                throw new DuplicateDocumentException(duplicate.get().getId());
            }
        }
        log.error("Upload metadata insert failed before commit for user {} storageKey={} (traceId={})",
                userId, storageKey, traceId, ex);
        throw new UploadFailedException();
    }

    private DocumentUploadResponse handleAmbiguousCommit(UUID userId, String storageKey,
            PgSessionIdentity originalSession, String traceId, RuntimeException ex) {
        log.warn("Upload commit outcome ambiguous for user {} storageKey={} (traceId={}): {}",
                userId, storageKey, traceId, ex.getClass().getSimpleName());
        VerificationResult result = outcomeVerifier.verify(storageKey, originalSession);
        return switch (result) {
            case Committed committed -> {
                Document doc = committed.document();
                // Explicitly dispatch because the AFTER_COMMIT event did not fire when commit threw.
                processingDispatcher.submit(doc.getId(), traceId);
                log.info("Ambiguous upload commit confirmed committed: document={} user={}", doc.getId(), userId);
                yield DocumentUploadResponse.from(doc);
            }
            case Absent ignored -> {
                compensateDelete(storageKey);
                throw new UploadFailedException();
            }
            case Unknown ignored -> throw new UploadOutcomeUnknownException();
        };
    }

    private PgSessionIdentity currentSessionIdentity() {
        return jdbc.queryForObject("""
                SELECT pg_backend_pid() AS pid, backend_start
                FROM   pg_stat_activity
                WHERE  pid = pg_backend_pid()
                """,
                (rs, rowNum) -> new PgSessionIdentity(
                        rs.getInt("pid"),
                        rs.getObject("backend_start", OffsetDateTime.class)));
    }

    private Optional<Document> lookupDuplicateSafely(UUID userId, String sha256Hex) {
        try {
            return documents.findByUserIdAndContentHash(userId, sha256Hex);
        } catch (RuntimeException lookupEx) {
            log.warn("Failed to look up existing duplicate document for user {}", userId, lookupEx);
            return Optional.empty();
        }
    }

    private void compensateDelete(String storageKey) {
        try {
            fileStorage.deleteIfExists(storageKey);
        } catch (StorageException deleteEx) {
            log.warn("Compensating delete failed for storageKey={}; reconciler will retry", storageKey, deleteEx);
        }
    }
}
