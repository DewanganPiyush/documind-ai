package com.documind.document;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.type.SqlTypes;

/**
 * Uploaded PDF document metadata, mapped to the 21-column {@code documents} table from {@code V1__init_schema.sql}
 * (docs/database-design.md). Flyway owns the schema; Hibernate only validates the mapping at startup.
 *
 * <p>Design choices:
 * <ul>
 *   <li>No public setters. New documents are created through {@link #newUploaded}; processing state transitions
 *       (claim, heartbeat, complete, fail, recover, reprocess) are performed with guarded native SQL updates so
 *       concurrent workers cannot overwrite each other.</li>
 *   <li>{@code userId} and {@code embeddingProfileId} are mapped as scalar foreign-key columns rather than lazy
 *       entity references, keeping ownership explicit with {@code open-in-view: false}.</li>
 *   <li>{@link #toString()} omits filenames, storage keys and content hashes.</li>
 * </ul>
 */
@Entity
@Table(name = "documents")
public class Document {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "original_filename", nullable = false, length = 255)
    private String originalFilename;

    @Column(name = "storage_key", nullable = false, unique = true, length = 255)
    private String storageKey;

    @Column(name = "content_type", nullable = false, length = 100)
    private String contentType;

    @Column(name = "size_bytes", nullable = false)
    private long sizeBytes;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "content_hash", nullable = false, length = 64)
    private String contentHash;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private DocumentStatus status;

    @Column(name = "page_count")
    private Integer pageCount;

    @Column(name = "chunk_count")
    private Integer chunkCount;

    @Column(name = "embedding_profile_id")
    private Long embeddingProfileId;

    @Column(name = "failure_reason", length = 500)
    private String failureReason;

    @Column(name = "processing_attempt_id")
    private UUID processingAttemptId;

    @Column(name = "processing_attempt_count", nullable = false)
    private int processingAttemptCount;

    @Column(name = "processing_worker", length = 100)
    private String processingWorker;

    @Column(name = "lease_expires_at")
    private Instant leaseExpiresAt;

    @Column(name = "heartbeat_at")
    private Instant heartbeatAt;

    @Column(name = "processing_started_at")
    private Instant processingStartedAt;

    @Column(name = "processing_completed_at")
    private Instant processingCompletedAt;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /** Required by JPA. */
    protected Document() {
    }

    private Document(UUID userId, String originalFilename, String storageKey, String contentType, long sizeBytes,
            String contentHash) {
        this.userId = userId;
        this.originalFilename = originalFilename;
        this.storageKey = storageKey;
        this.contentType = contentType;
        this.sizeBytes = sizeBytes;
        this.contentHash = contentHash;
        this.status = DocumentStatus.UPLOADED;
        this.processingAttemptCount = 0;
    }

    /** Creates a new document metadata row in status {@link DocumentStatus#UPLOADED}. */
    public static Document newUploaded(UUID userId, String originalFilename, String storageKey, String contentType,
            long sizeBytes, String contentHash) {
        return new Document(userId, originalFilename, storageKey, contentType, sizeBytes, contentHash);
    }

    public UUID getId() {
        return id;
    }

    public UUID getUserId() {
        return userId;
    }

    public String getOriginalFilename() {
        return originalFilename;
    }

    public String getStorageKey() {
        return storageKey;
    }

    public String getContentType() {
        return contentType;
    }

    public long getSizeBytes() {
        return sizeBytes;
    }

    public String getContentHash() {
        return contentHash;
    }

    public DocumentStatus getStatus() {
        return status;
    }

    public Integer getPageCount() {
        return pageCount;
    }

    public Integer getChunkCount() {
        return chunkCount;
    }

    public Long getEmbeddingProfileId() {
        return embeddingProfileId;
    }

    public String getFailureReason() {
        return failureReason;
    }

    public UUID getProcessingAttemptId() {
        return processingAttemptId;
    }

    public int getProcessingAttemptCount() {
        return processingAttemptCount;
    }

    public String getProcessingWorker() {
        return processingWorker;
    }

    public Instant getLeaseExpiresAt() {
        return leaseExpiresAt;
    }

    public Instant getHeartbeatAt() {
        return heartbeatAt;
    }

    public Instant getProcessingStartedAt() {
        return processingStartedAt;
    }

    public Instant getProcessingCompletedAt() {
        return processingCompletedAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    @Override
    public String toString() {
        return "Document[id=" + id + ", userId=" + userId + ", status=" + status + ", sizeBytes=" + sizeBytes
                + ", processingAttemptCount=" + processingAttemptCount + "]";
    }
}
