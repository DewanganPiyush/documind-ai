package com.documind.document;

import com.documind.document.storage.FileStorageService;
import com.documind.document.storage.StoredFileEntry;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Array;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Two-phase, fail-safe storage reconciler (docs/architecture.md, §3.6).
 *
 * <p>Phase 1 performs read-only scans to collect orphan candidates, stale temp files, and missing-file warnings.
 * Phase 2 runs only after every filesystem scan and PostgreSQL lookup completed cleanly, enforcing both the
 * dry-run switch ({@code documind.storage.orphan-delete-enabled=false}) and the mass-deletion guard
 * (&gt;20 orphans AND &gt;{@code orphan-max-delete-ratio} of stored files). A database outage or incomplete
 * query result always aborts before deleting any file.
 */
@Component
public class StorageReconciliationJob {

    static final int DEFAULT_BATCH_SIZE = 500;
    static final int MASS_DELETION_MIN_FILES = 20;

    private static final String EXISTING_KEYS_SQL = """
            SELECT storage_key FROM documents WHERE storage_key = ANY(?)
            """;
    private static final String FIRST_DOCUMENT_BATCH_SQL = """
            SELECT id, storage_key FROM documents ORDER BY id ASC LIMIT ?
            """;
    private static final String NEXT_DOCUMENT_BATCH_SQL = """
            SELECT id, storage_key FROM documents WHERE id > ? ORDER BY id ASC LIMIT ?
            """;

    private static final Logger log = LoggerFactory.getLogger(StorageReconciliationJob.class);

    private final FileStorageService fileStorage;
    private final JdbcTemplate jdbc;
    private final StorageProperties storageProperties;
    private final MeterRegistry meterRegistry;
    private final boolean startupReconcileEnabled;
    private final Clock clock;
    private final int batchSize;
    private final AtomicBoolean running = new AtomicBoolean(false);

    @Autowired
    public StorageReconciliationJob(
            FileStorageService fileStorage,
            JdbcTemplate jdbc,
            StorageProperties storageProperties,
            MeterRegistry meterRegistry,
            @Value("${documind.scheduling.enabled:true}") boolean startupReconcileEnabled) {
        this(fileStorage, jdbc, storageProperties, meterRegistry, startupReconcileEnabled,
                Clock.systemUTC(), DEFAULT_BATCH_SIZE);
    }

    StorageReconciliationJob(
            FileStorageService fileStorage,
            JdbcTemplate jdbc,
            StorageProperties storageProperties,
            MeterRegistry meterRegistry,
            boolean startupReconcileEnabled,
            Clock clock,
            int batchSize) {
        this.fileStorage = Objects.requireNonNull(fileStorage, "fileStorage must not be null");
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc must not be null");
        this.storageProperties = Objects.requireNonNull(storageProperties, "storageProperties must not be null");
        this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry must not be null");
        if (batchSize < 1) {
            throw new IllegalArgumentException("batchSize must be >= 1");
        }
        this.startupReconcileEnabled = startupReconcileEnabled;
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.batchSize = batchSize;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void runOnStartup() {
        if (!startupReconcileEnabled) {
            return;
        }
        runSafely("startup");
    }

    @Scheduled(
            fixedDelayString = "${documind.storage.reconcile-interval:1h}",
            initialDelayString = "${documind.storage.reconcile-interval:1h}")
    public void runScheduledReconciliation() {
        runSafely("scheduled");
    }

    private void runSafely(String trigger) {
        try {
            ReconciliationReport report = reconcile();
            if (report.hasActivity()) {
                log.info("Storage reconciliation ({}) finished: total={}, orphansFound={}, orphansDeleted={}, "
                                + "deleteFailed={}, graceProtected={}, staleTempFound={}, staleTempDeleted={}, "
                                + "missingFiles={}, dryRun={}, aborted={}, massDeleteBlocked={}",
                        trigger, report.totalStoredFiles(), report.orphansFound(), report.orphansDeleted(),
                        report.orphanDeleteFailures(), report.graceProtectedOrphans(), report.staleTempFound(),
                        report.staleTempDeleted(), report.missingFiles(), report.dryRun(), report.aborted(),
                        report.massDeletionGuardTriggered());
            }
        } catch (RuntimeException ex) {
            log.error("Storage reconciliation ({}) failed unexpectedly; will retry on next run", trigger, ex);
        }
    }

    public ReconciliationReport reconcile() {
        if (!running.compareAndSet(false, true)) {
            log.info("Skipping storage reconciliation because another run is already in progress");
            return ReconciliationReport.skipped();
        }
        try {
            return executeReconciliation();
        } finally {
            running.set(false);
        }
    }

    private ReconciliationReport executeReconciliation() {
        Instant cutoff = clock.instant().minus(storageProperties.orphanGracePeriod());
        boolean dryRun = !storageProperties.orphanDeleteEnabled();

        int totalStoredFiles = 0;
        int graceProtectedOrphans = 0;
        List<String> orphanCandidates = new ArrayList<>();
        List<String> staleTempCandidates = new ArrayList<>();
        int missingFiles = 0;

        // Phase 1: strictly read-only scan and collect; zero deletions occur here.
        try {
            List<StoredFileEntry> storedBatch = new ArrayList<>(batchSize);
            try (Stream<StoredFileEntry> stream = fileStorage.listStoredFiles()) {
                var iterator = stream.iterator();
                while (iterator.hasNext()) {
                    StoredFileEntry entry = iterator.next();
                    totalStoredFiles++;
                    storedBatch.add(entry);
                    if (storedBatch.size() == batchSize) {
                        graceProtectedOrphans += classifyStoredBatch(storedBatch, cutoff, orphanCandidates);
                        storedBatch.clear();
                    }
                }
            }
            if (!storedBatch.isEmpty()) {
                graceProtectedOrphans += classifyStoredBatch(storedBatch, cutoff, orphanCandidates);
                storedBatch.clear();
            }

            try (Stream<StoredFileEntry> stagedStream = fileStorage.listStagedFiles()) {
                var iterator = stagedStream.iterator();
                while (iterator.hasNext()) {
                    StoredFileEntry entry = iterator.next();
                    if (entry.lastModified().isBefore(cutoff)) {
                        staleTempCandidates.add(entry.key());
                    }
                }
            }

            missingFiles = detectMissingFiles();
        } catch (RuntimeException ex) {
            meterRegistry.counter("documind.storage.reconcile.aborted").increment();
            log.warn("Storage reconciliation aborted before deletion phase: {}", ex.getMessage(), ex);
            return ReconciliationReport.aborted(dryRun);
        }

        if (!orphanCandidates.isEmpty()) {
            meterRegistry.counter("documind.storage.orphans.found").increment(orphanCandidates.size());
        }
        if (missingFiles > 0) {
            meterRegistry.counter("documind.storage.missing_files").increment(missingFiles);
        }

        // Phase 2: safety guards and idempotent deletion.
        if (dryRun) {
            log.info("Storage reconciliation dry run: orphansFound={}, staleTempFound={}, graceProtected={}, "
                            + "missingFiles={}",
                    orphanCandidates.size(), staleTempCandidates.size(), graceProtectedOrphans, missingFiles);
            return new ReconciliationReport(totalStoredFiles, orphanCandidates.size(), 0, 0,
                    graceProtectedOrphans, staleTempCandidates.size(), 0, missingFiles, true, false, false);
        }

        double deleteRatio = totalStoredFiles == 0 ? 0.0 : (double) orphanCandidates.size() / totalStoredFiles;
        if (orphanCandidates.size() > MASS_DELETION_MIN_FILES
                && deleteRatio > storageProperties.orphanMaxDeleteRatio()) {
            meterRegistry.counter("documind.storage.reconcile.mass_delete_blocked").increment();
            log.error("Storage reconciliation mass-deletion guard triggered: would delete {} of {} stored files "
                            + "({}%, limit {}%). No files were deleted.",
                    orphanCandidates.size(), totalStoredFiles,
                    String.format("%.1f", deleteRatio * 100.0),
                    String.format("%.1f", storageProperties.orphanMaxDeleteRatio() * 100.0));
            return new ReconciliationReport(totalStoredFiles, orphanCandidates.size(), 0, 0,
                    graceProtectedOrphans, staleTempCandidates.size(), 0, missingFiles, false, false, true);
        }

        int orphansDeleted = 0;
        int orphanDeleteFailures = 0;
        for (String key : orphanCandidates) {
            try {
                if (fileStorage.deleteIfExists(key)) {
                    orphansDeleted++;
                    meterRegistry.counter("documind.storage.orphans.deleted").increment();
                }
            } catch (RuntimeException ex) {
                orphanDeleteFailures++;
                meterRegistry.counter("documind.storage.orphans.delete_failed").increment();
                log.warn("Failed to delete orphan file {}; will retry on next reconciliation run", key, ex);
            }
        }

        int staleTempDeleted = 0;
        for (String stagingId : staleTempCandidates) {
            try {
                if (fileStorage.deleteStagedIfExists(stagingId)) {
                    staleTempDeleted++;
                    meterRegistry.counter("documind.storage.temp.deleted").increment();
                }
            } catch (RuntimeException ex) {
                log.warn("Failed to delete stale temp file {}; will retry on next reconciliation run", stagingId, ex);
            }
        }

        return new ReconciliationReport(totalStoredFiles, orphanCandidates.size(), orphansDeleted,
                orphanDeleteFailures, graceProtectedOrphans, staleTempCandidates.size(), staleTempDeleted,
                missingFiles, false, false, false);
    }

    private int classifyStoredBatch(List<StoredFileEntry> batch, Instant cutoff, List<String> orphanCandidates) {
        Set<String> existingKeys = findExistingStorageKeys(batch);
        int graceProtected = 0;
        for (StoredFileEntry entry : batch) {
            if (existingKeys.contains(entry.key())) {
                continue;
            }
            if (entry.lastModified().isBefore(cutoff)) {
                orphanCandidates.add(entry.key());
            } else {
                graceProtected++;
            }
        }
        return graceProtected;
    }

    private Set<String> findExistingStorageKeys(List<StoredFileEntry> batch) {
        String[] keys = batch.stream().map(StoredFileEntry::key).toArray(String[]::new);
        List<String> rows = jdbc.query(
                EXISTING_KEYS_SQL,
                ps -> {
                    Array sqlArray = ps.getConnection().createArrayOf("varchar", keys);
                    ps.setArray(1, sqlArray);
                },
                (rs, rowNum) -> rs.getString("storage_key"));
        if (rows == null) {
            throw new ReconciliationAbortException("Storage key lookup returned null result");
        }
        Set<String> existing = new HashSet<>(rows.size());
        for (String key : rows) {
            if (key == null) {
                throw new ReconciliationAbortException("Storage key lookup returned an unexpected null key");
            }
            existing.add(key);
        }
        return existing;
    }

    private int detectMissingFiles() {
        int missing = 0;
        UUID lastSeenId = null;
        while (true) {
            List<DocumentFileRef> batch = findDocumentBatch(lastSeenId);
            if (batch.isEmpty()) {
                return missing;
            }
            for (DocumentFileRef ref : batch) {
                if (ref == null || ref.id() == null || ref.storageKey() == null) {
                    throw new ReconciliationAbortException("Document batch lookup returned incomplete row data");
                }
                if (!fileStorage.exists(ref.storageKey())) {
                    missing++;
                    log.warn("Missing physical file for document {} (storageKey={})", ref.id(), ref.storageKey());
                }
            }
            if (batch.size() < batchSize) {
                return missing;
            }
            lastSeenId = batch.getLast().id();
        }
    }

    private List<DocumentFileRef> findDocumentBatch(UUID lastSeenId) {
        List<DocumentFileRef> rows = lastSeenId == null
                ? jdbc.query(FIRST_DOCUMENT_BATCH_SQL, (rs, rowNum) -> new DocumentFileRef(
                        rs.getObject("id", UUID.class), rs.getString("storage_key")), batchSize)
                : jdbc.query(NEXT_DOCUMENT_BATCH_SQL, (rs, rowNum) -> new DocumentFileRef(
                        rs.getObject("id", UUID.class), rs.getString("storage_key")), lastSeenId, batchSize);
        if (rows == null) {
            throw new ReconciliationAbortException("Document batch lookup returned null result");
        }
        return rows;
    }

    private record DocumentFileRef(UUID id, String storageKey) {
    }

    private static final class ReconciliationAbortException extends RuntimeException {
        ReconciliationAbortException(String message) {
            super(message);
        }
    }

    public record ReconciliationReport(
            int totalStoredFiles,
            int orphansFound,
            int orphansDeleted,
            int orphanDeleteFailures,
            int graceProtectedOrphans,
            int staleTempFound,
            int staleTempDeleted,
            int missingFiles,
            boolean dryRun,
            boolean aborted,
            boolean massDeletionGuardTriggered) {

        static ReconciliationReport aborted(boolean dryRun) {
            return new ReconciliationReport(0, 0, 0, 0, 0, 0, 0, 0, dryRun, true, false);
        }

        static ReconciliationReport skipped() {
            return new ReconciliationReport(0, 0, 0, 0, 0, 0, 0, 0, false, false, false);
        }

        public boolean hasActivity() {
            return orphansFound > 0 || orphansDeleted > 0 || orphanDeleteFailures > 0
                    || graceProtectedOrphans > 0 || staleTempFound > 0 || staleTempDeleted > 0
                    || missingFiles > 0 || aborted || massDeletionGuardTriggered;
        }
    }
}
