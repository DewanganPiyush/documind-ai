package com.documind.ingestion;

import com.documind.document.DocumentStatus;
import com.documind.document.DocumentStatusView;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/**
 * Conditional PostgreSQL operations for document processing attempts, leases, fencing, and recovery
 * (docs/architecture.md, §3.3).
 *
 * <p>Every state transition executes as a single atomic {@code UPDATE} using PostgreSQL {@code now()} for
 * lease timing and explicitly sets {@code updated_at = now()}. Workers must match their own
 * {@code processing_attempt_id} and {@code lease_expires_at > now()} on every heartbeat, completion, and
 * failure write so stale or superseded attempts can never overwrite a newer attempt.
 */
@Repository
public class DocumentAttemptRepository {

    static final int MAX_WORKER_ID_LENGTH = 100;
    static final int MAX_FAILURE_REASON_LENGTH = 500;

    private static final String CLAIM_SQL = """
            UPDATE documents
            SET    status = 'PROCESSING',
                   processing_attempt_id = ?,
                   processing_attempt_count = processing_attempt_count + 1,
                   processing_worker = ?,
                   failure_reason = NULL,
                   processing_started_at = now(),
                   heartbeat_at = now(),
                   lease_expires_at = now() + make_interval(secs => ?),
                   updated_at = now()
            WHERE  id = ?
              AND  status = 'UPLOADED'
            RETURNING id, user_id, storage_key, processing_attempt_id, processing_attempt_count,
                      processing_worker, processing_started_at, lease_expires_at
            """;

    private static final String HEARTBEAT_SQL = """
            UPDATE documents
            SET    heartbeat_at = now(),
                   lease_expires_at = now() + make_interval(secs => ?),
                   updated_at = now()
            WHERE  id = ?
              AND  status = 'PROCESSING'
              AND  processing_attempt_id = ?
              AND  lease_expires_at > now()
            """;

    private static final String COMPLETE_SQL = """
            UPDATE documents
            SET    status = 'COMPLETED',
                   page_count = ?,
                   chunk_count = ?,
                   embedding_profile_id = ?,
                   failure_reason = NULL,
                   processing_completed_at = now(),
                   lease_expires_at = NULL,
                   updated_at = now()
            WHERE  id = ?
              AND  status = 'PROCESSING'
              AND  processing_attempt_id = ?
              AND  lease_expires_at > now()
            """;

    private static final String FAIL_SQL = """
            UPDATE documents
            SET    status = 'FAILED',
                   failure_reason = ?,
                   lease_expires_at = NULL,
                   updated_at = now()
            WHERE  id = ?
              AND  status = 'PROCESSING'
              AND  processing_attempt_id = ?
              AND  lease_expires_at > now()
            """;

    private static final String FAIL_OR_REQUEUE_SQL = """
            UPDATE documents
            SET    status = CASE WHEN processing_attempt_count < ? THEN 'UPLOADED' ELSE 'FAILED' END,
                   failure_reason = CASE WHEN processing_attempt_count < ? THEN NULL ELSE ? END,
                   processing_attempt_id = CASE WHEN processing_attempt_count < ? THEN NULL ELSE processing_attempt_id END,
                   lease_expires_at = NULL,
                   updated_at = now()
            WHERE  id = ?
              AND  status = 'PROCESSING'
              AND  processing_attempt_id = ?
              AND  lease_expires_at > now()
            RETURNING status
            """;

    private static final String RECOVER_EXPIRED_SQL = """
            UPDATE documents
            SET    status = CASE WHEN processing_attempt_count < ? THEN 'UPLOADED' ELSE 'FAILED' END,
                   failure_reason = CASE WHEN processing_attempt_count < ? THEN NULL ELSE ? END,
                   processing_attempt_id = NULL,
                   lease_expires_at = NULL,
                   updated_at = now()
            WHERE  status = 'PROCESSING'
              AND  lease_expires_at < now()
            RETURNING id, status, processing_attempt_count
            """;

    private static final String FIND_STALE_UPLOADED_SQL = """
            SELECT id
            FROM   documents
            WHERE  status = 'UPLOADED'
              AND  updated_at < now() - make_interval(secs => ?)
            ORDER  BY updated_at ASC
            LIMIT  ?
            """;

    private static final String REQUEUE_FOR_REPROCESS_SQL = """
            UPDATE documents
            SET    status = 'UPLOADED',
                   processing_attempt_id = NULL,
                   processing_attempt_count = 0,
                   processing_worker = NULL,
                   failure_reason = NULL,
                   lease_expires_at = NULL,
                   heartbeat_at = NULL,
                   processing_started_at = NULL,
                   processing_completed_at = NULL,
                   updated_at = now()
            WHERE  id = ?
              AND  user_id = ?
              AND  (status = 'FAILED'
                    OR (status = 'COMPLETED' AND embedding_profile_id IS DISTINCT FROM ?))
            RETURNING id, status, failure_reason, updated_at
            """;

    private static final String DELETE_IF_NOT_PROCESSING_SQL = """
            DELETE FROM documents
            WHERE  id = ?
              AND  user_id = ?
              AND  status <> 'PROCESSING'
            RETURNING storage_key
            """;

    private static final RowMapper<ClaimedDocument> CLAIMED_ROW_MAPPER = (rs, rowNum) -> {
        Timestamp started = rs.getTimestamp("processing_started_at");
        Timestamp leaseExpires = rs.getTimestamp("lease_expires_at");
        return new ClaimedDocument(
                rs.getObject("id", UUID.class),
                rs.getObject("user_id", UUID.class),
                rs.getString("storage_key"),
                rs.getObject("processing_attempt_id", UUID.class),
                rs.getInt("processing_attempt_count"),
                rs.getString("processing_worker"),
                started == null ? null : started.toInstant(),
                leaseExpires == null ? null : leaseExpires.toInstant());
    };

    private static final RowMapper<RecoveredDocument> RECOVERED_ROW_MAPPER = (rs, rowNum) ->
            new RecoveredDocument(
                    rs.getObject("id", UUID.class),
                    DocumentStatus.valueOf(rs.getString("status")),
                    rs.getInt("processing_attempt_count"));

    private final JdbcTemplate jdbc;

    public DocumentAttemptRepository(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc must not be null");
    }

    /** Atomically claims an {@code UPLOADED} document with a fresh fencing {@code attemptId}. */
    public Optional<ClaimedDocument> claim(UUID documentId, UUID attemptId, String workerId,
            Duration leaseDuration) {
        Objects.requireNonNull(documentId, "documentId must not be null");
        Objects.requireNonNull(attemptId, "attemptId must not be null");
        Objects.requireNonNull(workerId, "workerId must not be null");
        requirePositive(leaseDuration, "leaseDuration");

        List<ClaimedDocument> rows = jdbc.query(
                CLAIM_SQL,
                CLAIMED_ROW_MAPPER,
                attemptId,
                truncate(workerId, MAX_WORKER_ID_LENGTH),
                toSeconds(leaseDuration),
                documentId);
        return rows.stream().findFirst();
    }

    /** Renews an active, unexpired lease owned by {@code attemptId}. */
    public boolean heartbeat(UUID documentId, UUID attemptId, Duration leaseDuration) {
        Objects.requireNonNull(documentId, "documentId must not be null");
        Objects.requireNonNull(attemptId, "attemptId must not be null");
        requirePositive(leaseDuration, "leaseDuration");

        int updated = jdbc.update(HEARTBEAT_SQL, toSeconds(leaseDuration), documentId, attemptId);
        return updated == 1;
    }

    /**
     * Marks a document {@code COMPLETED} only if {@code attemptId} still holds an unexpired lease. Must be the
     * first statement in the completion transaction so PostgreSQL acquires the row lock before chunk writes.
     */
    public boolean complete(UUID documentId, UUID attemptId, int pageCount, int chunkCount,
            long embeddingProfileId) {
        Objects.requireNonNull(documentId, "documentId must not be null");
        Objects.requireNonNull(attemptId, "attemptId must not be null");

        int updated = jdbc.update(
                COMPLETE_SQL,
                pageCount,
                chunkCount,
                embeddingProfileId,
                documentId,
                attemptId);
        return updated == 1;
    }

    /** Marks a document {@code FAILED} with a user-safe message if {@code attemptId} holds an unexpired lease. */
    public boolean fail(UUID documentId, UUID attemptId, String safeFailureReason) {
        Objects.requireNonNull(documentId, "documentId must not be null");
        Objects.requireNonNull(attemptId, "attemptId must not be null");
        Objects.requireNonNull(safeFailureReason, "safeFailureReason must not be null");

        int updated = jdbc.update(
                FAIL_SQL,
                truncate(safeFailureReason, MAX_FAILURE_REASON_LENGTH),
                documentId,
                attemptId);
        return updated == 1;
    }

    /**
     * Handles a retryable failure for {@code attemptId} only if it still holds an unexpired lease.
     * Re-queues the document to {@code UPLOADED} while {@code processing_attempt_count < maxAttempts},
     * otherwise transitions it to terminal {@code FAILED} with {@code safeFailureReason}.
     *
     * @return the resulting {@link DocumentStatus} ({@code UPLOADED} or {@code FAILED}), or empty if the
     *         attempt's lease expired or was superseded
     */
    public Optional<DocumentStatus> failOrRequeueForRetry(UUID documentId, UUID attemptId, int maxAttempts,
            String safeFailureReason) {
        Objects.requireNonNull(documentId, "documentId must not be null");
        Objects.requireNonNull(attemptId, "attemptId must not be null");
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts must be >= 1");
        }
        Objects.requireNonNull(safeFailureReason, "safeFailureReason must not be null");

        List<DocumentStatus> rows = jdbc.query(
                FAIL_OR_REQUEUE_SQL,
                (rs, rowNum) -> DocumentStatus.valueOf(rs.getString("status")),
                maxAttempts,
                maxAttempts,
                truncate(safeFailureReason, MAX_FAILURE_REASON_LENGTH),
                maxAttempts,
                documentId,
                attemptId);
        return rows.stream().findFirst();
    }

    /**
     * Recovers all {@code PROCESSING} rows whose lease expired in the past, re-queuing those below
     * {@code maxAttempts} to {@code UPLOADED} and marking exhausted rows {@code FAILED}.
     */
    public List<RecoveredDocument> recoverExpiredLeases(int maxAttempts, String exhaustedFailureReason) {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts must be >= 1");
        }
        Objects.requireNonNull(exhaustedFailureReason, "exhaustedFailureReason must not be null");

        return jdbc.query(
                RECOVER_EXPIRED_SQL,
                RECOVERED_ROW_MAPPER,
                maxAttempts,
                maxAttempts,
                truncate(exhaustedFailureReason, MAX_FAILURE_REASON_LENGTH));
    }

    /** Finds {@code UPLOADED} documents that have not been claimed within {@code staleAge}. */
    public List<UUID> findStaleUploaded(Duration staleAge, int limit) {
        requirePositive(staleAge, "staleAge");
        if (limit < 1) {
            throw new IllegalArgumentException("limit must be >= 1");
        }
        return jdbc.query(
                FIND_STALE_UPLOADED_SQL,
                (rs, rowNum) -> rs.getObject("id", UUID.class),
                toSeconds(staleAge),
                limit);
    }

    /**
     * Atomically resets an eligible document ({@code FAILED}, or {@code COMPLETED} with a non-active embedding
     * profile) back to {@code UPLOADED} and clears prior processing metadata. Existing chunks are intentionally
     * left intact and replaced atomically only when the next processing attempt commits {@code COMPLETED}.
     */
    public Optional<DocumentStatusView> requeueForReprocess(UUID documentId, UUID userId, long activeProfileId) {
        Objects.requireNonNull(documentId, "documentId must not be null");
        Objects.requireNonNull(userId, "userId must not be null");

        List<DocumentStatusView> rows = jdbc.query(
                REQUEUE_FOR_REPROCESS_SQL,
                (rs, rowNum) -> new DocumentStatusView(
                        rs.getObject("id", UUID.class),
                        DocumentStatus.valueOf(rs.getString("status")),
                        rs.getString("failure_reason"),
                        rs.getTimestamp("updated_at").toInstant()),
                documentId,
                userId,
                activeProfileId);
        return rows.stream().findFirst();
    }

    /**
     * Atomically deletes a user-owned document unless it is currently {@code PROCESSING}. Database foreign-key
     * cascades remove {@code document_chunks} and document-scoped {@code conversations} in the same transaction.
     *
     * @return the deleted document's {@code storage_key} for post-commit file cleanup, or empty if the document
     *         does not exist for this user or is currently {@code PROCESSING}
     */
    public Optional<String> deleteIfNotProcessing(UUID documentId, UUID userId) {
        Objects.requireNonNull(documentId, "documentId must not be null");
        Objects.requireNonNull(userId, "userId must not be null");

        List<String> rows = jdbc.query(
                DELETE_IF_NOT_PROCESSING_SQL,
                (rs, rowNum) -> rs.getString("storage_key"),
                documentId,
                userId);
        return rows.stream().findFirst();
    }

    private static void requirePositive(Duration duration, String name) {
        Objects.requireNonNull(duration, name + " must not be null");
        if (duration.isZero() || duration.isNegative()) {
            throw new IllegalArgumentException(name + " must be strictly positive");
        }
    }

    private static double toSeconds(Duration duration) {
        return duration.getSeconds() + (duration.getNano() / 1_000_000_000.0);
    }

    private static String truncate(String value, int maxLength) {
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    public record ClaimedDocument(
            UUID documentId,
            UUID userId,
            String storageKey,
            UUID attemptId,
            int attemptCount,
            String workerId,
            Instant startedAt,
            Instant leaseExpiresAt) {
    }

    public record RecoveredDocument(
            UUID documentId,
            DocumentStatus newStatus,
            int attemptCount) {
    }
}
