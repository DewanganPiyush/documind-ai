package com.documind.ingestion;

import com.documind.document.DocumentStatus;
import com.documind.ingestion.DocumentAttemptRepository.RecoveredDocument;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Periodically recovers documents left with expired processing leases and re-submits stale {@code UPLOADED}
 * documents that were never claimed (e.g. executor saturation or crash immediately after commit).
 *
 * <p>All state transitions are conditional PostgreSQL statements in {@link DocumentAttemptRepository}, so
 * running multiple instances simultaneously requires no distributed lock (ShedLock/Redis).
 */
@Component
public class ProcessingRecoveryJob {

    public static final String EXHAUSTED_FAILURE_REASON =
            "Processing was interrupted repeatedly. Please retry.";
    static final int STALE_UPLOAD_BATCH_LIMIT = 100;

    private static final Logger log = LoggerFactory.getLogger(ProcessingRecoveryJob.class);

    private final DocumentAttemptRepository attemptRepository;
    private final DocumentProcessingDispatcher dispatcher;
    private final ProcessingProperties processingProperties;
    private final MeterRegistry meterRegistry;

    public ProcessingRecoveryJob(DocumentAttemptRepository attemptRepository,
            DocumentProcessingDispatcher dispatcher,
            ProcessingProperties processingProperties,
            MeterRegistry meterRegistry) {
        this.attemptRepository = Objects.requireNonNull(attemptRepository, "attemptRepository required");
        this.dispatcher = Objects.requireNonNull(dispatcher, "dispatcher required");
        this.processingProperties = Objects.requireNonNull(processingProperties, "processingProperties required");
        this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry required");
    }

    @Scheduled(fixedDelayString = "${documind.processing.recovery-interval:60s}")
    public void runScheduledRecovery() {
        try {
            RecoveryReport report = recover();
            if (report.hasActivity()) {
                log.info("Processing recovery sweep completed: requeued={}, exhausted={}, staleSubmitted={}, rejected={}",
                        report.requeuedCount(), report.exhaustedCount(),
                        report.staleSubmittedCount(), report.rejectedCount());
            }
        } catch (RuntimeException ex) {
            log.error("Processing recovery sweep failed; will retry on next interval", ex);
        }
    }

    public RecoveryReport recover() {
        String recoveryTraceId = "rec-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        List<RecoveredDocument> recovered = attemptRepository.recoverExpiredLeases(
                processingProperties.maxAttempts(), EXHAUSTED_FAILURE_REASON);

        int requeued = 0;
        int exhausted = 0;
        int staleSubmitted = 0;
        int rejected = 0;
        boolean queueSaturated = false;
        Set<UUID> submitted = new HashSet<>();

        for (RecoveredDocument doc : recovered) {
            if (doc.newStatus() == DocumentStatus.FAILED) {
                exhausted++;
                meterRegistry.counter("documind.processing.recovered_failed").increment();
                log.warn("Document {} exceeded max processing attempts ({}) and was marked FAILED",
                        doc.documentId(), doc.attemptCount());
                continue;
            }
            requeued++;
            meterRegistry.counter("documind.processing.requeued").increment();
            if (queueSaturated) {
                rejected++;
                continue;
            }
            if (dispatcher.submit(doc.documentId(), recoveryTraceId)) {
                submitted.add(doc.documentId());
            } else {
                queueSaturated = true;
                rejected++;
            }
        }

        if (!queueSaturated) {
            List<UUID> staleIds = attemptRepository.findStaleUploaded(
                    processingProperties.staleUploadAge(), STALE_UPLOAD_BATCH_LIMIT);
            for (UUID staleId : staleIds) {
                if (submitted.contains(staleId)) {
                    continue;
                }
                if (dispatcher.submit(staleId, recoveryTraceId)) {
                    staleSubmitted++;
                    submitted.add(staleId);
                } else {
                    rejected++;
                    break;
                }
            }
        }

        return new RecoveryReport(requeued, exhausted, staleSubmitted, rejected);
    }

    public record RecoveryReport(int requeuedCount, int exhaustedCount, int staleSubmittedCount, int rejectedCount) {
        public boolean hasActivity() {
            return requeuedCount > 0 || exhaustedCount > 0 || staleSubmittedCount > 0 || rejectedCount > 0;
        }
    }
}
