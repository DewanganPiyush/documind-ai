package com.documind.document;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Resolves ambiguous upload commit outcomes on a fresh database connection (docs/architecture.md, §3.6.1).
 *
 * <p>When a failure occurs during {@code COMMIT}, PostgreSQL may have committed the row without returning the
 * confirmation. This verifier checks both {@code documents} and {@code pg_stat_activity} inside a
 * {@code REQUIRES_NEW} read-only transaction so a file is only deleted when the original transaction is
 * confirmed ended without committing.
 */
@Component
public class UploadOutcomeVerifier {

    private static final Logger log = LoggerFactory.getLogger(UploadOutcomeVerifier.class);

    static final String METRIC_NAME = "documind.upload.commit_ambiguous";
    private static final List<Duration> DEFAULT_RETRY_DELAYS =
            List.of(Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(4));

    private final TransactionTemplate requiresNewTx;
    private final JdbcTemplate jdbc;
    private final DocumentRepository documents;
    private final MeterRegistry meterRegistry;
    private final List<Duration> retryDelays;
    private final Sleeper sleeper;

    @Autowired
    public UploadOutcomeVerifier(PlatformTransactionManager transactionManager, JdbcTemplate jdbc,
            DocumentRepository documents, MeterRegistry meterRegistry) {
        this(transactionManager, jdbc, documents, meterRegistry, DEFAULT_RETRY_DELAYS, Sleeper.threadSleeper());
    }

    UploadOutcomeVerifier(PlatformTransactionManager transactionManager, JdbcTemplate jdbc,
            DocumentRepository documents, MeterRegistry meterRegistry, List<Duration> retryDelays, Sleeper sleeper) {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        template.setReadOnly(true);
        this.requiresNewTx = template;
        this.jdbc = jdbc;
        this.documents = documents;
        this.meterRegistry = meterRegistry;
        this.retryDelays = List.copyOf(retryDelays);
        this.sleeper = sleeper;
    }

    /** Outcome of verifying an ambiguous commit on a fresh connection. */
    public sealed interface VerificationResult permits Committed, Absent, Unknown {
    }

    public record Committed(Document document) implements VerificationResult {
    }

    public record Absent() implements VerificationResult {
    }

    public record Unknown() implements VerificationResult {
    }

    public VerificationResult verify(String storageKey, PgSessionIdentity originalSession) {
        try {
            if (originalSession == null) {
                Optional<Document> found = requiresNewTx.execute(status -> documents.findByStorageKey(storageKey));
                if (found != null && found.isPresent()) {
                    recordOutcome("committed");
                    return new Committed(found.get());
                }
                recordOutcome("unknown");
                return new Unknown();
            }

            int maxChecks = 1 + retryDelays.size();
            for (int attempt = 0; attempt < maxChecks; attempt++) {
                OutcomeProbe probe = requiresNewTx.execute(status -> probe(storageKey, originalSession));
                if (probe == null) {
                    recordOutcome("unknown");
                    return new Unknown();
                }
                if (probe.document() != null) {
                    recordOutcome("committed");
                    return new Committed(probe.document());
                }
                if (probe.verifierPid() == originalSession.pid()) {
                    log.warn("Ambiguous upload verification reused original DB session pid {}; keeping file",
                            originalSession.pid());
                    recordOutcome("unknown");
                    return new Unknown();
                }
                if (!probe.originalTxOpen()) {
                    recordOutcome("absent");
                    return new Absent();
                }
                if (attempt < retryDelays.size()) {
                    sleeper.sleep(retryDelays.get(attempt));
                }
            }
            log.warn("Original DB session pid {} remained open after {} check(s); keeping file as unknown outcome",
                    originalSession.pid(), maxChecks);
            recordOutcome("unknown");
            return new Unknown();
        } catch (RuntimeException ex) {
            log.warn("Unable to verify ambiguous upload commit outcome; keeping file safely: {}",
                    ex.getClass().getSimpleName());
            recordOutcome("unknown");
            return new Unknown();
        }
    }

    private OutcomeProbe probe(String storageKey, PgSessionIdentity originalSession) {
        ProbeRow row = jdbc.queryForObject("""
                SELECT pg_backend_pid() AS verifier_pid,
                       EXISTS (SELECT 1 FROM documents WHERE storage_key = ?) AS row_exists,
                       EXISTS (SELECT 1 FROM pg_stat_activity
                               WHERE pid = ? AND backend_start = ?
                                 AND (state IS NULL
                                      OR state IN ('active', 'idle in transaction')
                                      OR state = '<insufficient privilege>')) AS original_tx_open
                """,
                (rs, rowNum) -> new ProbeRow(
                        rs.getInt("verifier_pid"),
                        rs.getBoolean("row_exists"),
                        rs.getBoolean("original_tx_open")),
                storageKey, originalSession.pid(), originalSession.backendStart());
        if (row == null) {
            return null;
        }
        Document existing = row.rowExists() ? documents.findByStorageKey(storageKey).orElse(null) : null;
        return new OutcomeProbe(row.verifierPid(), existing, row.originalTxOpen());
    }

    private void recordOutcome(String outcome) {
        meterRegistry.counter(METRIC_NAME, "outcome", outcome).increment();
    }

    private record ProbeRow(int verifierPid, boolean rowExists, boolean originalTxOpen) {
    }

    private record OutcomeProbe(int verifierPid, Document document, boolean originalTxOpen) {
    }

    /** Abstraction over {@link Thread#sleep} so tests run deterministically without real waits. */
    @FunctionalInterface
    interface Sleeper {

        void sleep(Duration duration);

        static Sleeper threadSleeper() {
            return duration -> {
                try {
                    Thread.sleep(duration);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Interrupted while waiting to re-verify upload commit", e);
                }
            };
        }
    }
}
