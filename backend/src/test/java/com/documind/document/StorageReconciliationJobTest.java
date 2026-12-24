package com.documind.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.documind.document.StorageReconciliationJob.ReconciliationReport;
import com.documind.document.storage.FileStorageService;
import com.documind.document.storage.StorageException;
import com.documind.document.storage.StoredFileEntry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.lang.reflect.Method;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.scheduling.annotation.Scheduled;

class StorageReconciliationJobTest {

    private static final Instant NOW = Instant.parse("2026-12-24T12:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    void deletesAgedOrphansAndStaleTempFilesWhileProtectingRecentFilesAndReportingMissing() {
        FileStorageService storage = mock(FileStorageService.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        SimpleMeterRegistry meters = new SimpleMeterRegistry();

        String keptDbKey = UUID.randomUUID() + ".pdf";
        String agedOrphan = UUID.randomUUID() + ".pdf";
        String youngOrphan = UUID.randomUUID() + ".pdf";
        String missingDbKey = UUID.randomUUID() + ".pdf";
        String staleTemp = UUID.randomUUID() + ".part";
        String freshTemp = UUID.randomUUID() + ".part";

        when(storage.listStoredFiles()).thenReturn(Stream.of(
                new StoredFileEntry(keptDbKey, NOW.minus(Duration.ofHours(3))),
                new StoredFileEntry(agedOrphan, NOW.minus(Duration.ofHours(2))),
                new StoredFileEntry(youngOrphan, NOW.minus(Duration.ofMinutes(10)))));
        when(storage.listStagedFiles()).thenReturn(Stream.of(
                new StoredFileEntry(staleTemp, NOW.minus(Duration.ofHours(2))),
                new StoredFileEntry(freshTemp, NOW.minus(Duration.ofMinutes(5)))));
        when(storage.exists(keptDbKey)).thenReturn(true);
        when(storage.exists(missingDbKey)).thenReturn(false);
        when(storage.deleteIfExists(agedOrphan)).thenReturn(true);
        when(storage.deleteStagedIfExists(staleTemp)).thenReturn(true);

        stubExistingKeys(jdbc, List.of(keptDbKey));
        stubDocumentRows(jdbc, List.of(keptDbKey, missingDbKey));

        StorageReconciliationJob job = new StorageReconciliationJob(
                storage, jdbc, props(true, 0.5), meters, true, FIXED_CLOCK, 500);

        ReconciliationReport report = job.reconcile();

        assertThat(report.totalStoredFiles()).isEqualTo(3);
        assertThat(report.orphansFound()).isEqualTo(1);
        assertThat(report.orphansDeleted()).isEqualTo(1);
        assertThat(report.graceProtectedOrphans()).isEqualTo(1);
        assertThat(report.staleTempFound()).isEqualTo(1);
        assertThat(report.staleTempDeleted()).isEqualTo(1);
        assertThat(report.missingFiles()).isEqualTo(1);
        assertThat(report.aborted()).isFalse();
        assertThat(report.dryRun()).isFalse();
        assertThat(report.massDeletionGuardTriggered()).isFalse();

        verify(storage).deleteIfExists(agedOrphan);
        verify(storage, never()).deleteIfExists(youngOrphan);
        verify(storage, never()).deleteIfExists(keptDbKey);
        verify(storage).deleteStagedIfExists(staleTemp);
        verify(storage, never()).deleteStagedIfExists(freshTemp);
        assertThat(meters.counter("documind.storage.orphans.found").count()).isEqualTo(1.0);
        assertThat(meters.counter("documind.storage.orphans.deleted").count()).isEqualTo(1.0);
        assertThat(meters.counter("documind.storage.missing_files").count()).isEqualTo(1.0);
    }

    @Test
    void dryRunReportsWithoutDeletingAnything() {
        FileStorageService storage = mock(FileStorageService.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        String orphan = UUID.randomUUID() + ".pdf";
        String staleTemp = UUID.randomUUID() + ".part";

        when(storage.listStoredFiles()).thenReturn(Stream.of(
                new StoredFileEntry(orphan, NOW.minus(Duration.ofHours(5)))));
        when(storage.listStagedFiles()).thenReturn(Stream.of(
                new StoredFileEntry(staleTemp, NOW.minus(Duration.ofHours(5)))));
        stubExistingKeys(jdbc, List.of());
        stubDocumentRows(jdbc, List.of());

        StorageReconciliationJob job = new StorageReconciliationJob(
                storage, jdbc, props(false, 0.5), meters, true, FIXED_CLOCK, 500);

        ReconciliationReport report = job.reconcile();

        assertThat(report.dryRun()).isTrue();
        assertThat(report.orphansFound()).isEqualTo(1);
        assertThat(report.orphansDeleted()).isZero();
        assertThat(report.staleTempFound()).isEqualTo(1);
        assertThat(report.staleTempDeleted()).isZero();
        verify(storage, never()).deleteIfExists(anyString());
        verify(storage, never()).deleteStagedIfExists(anyString());
    }

    @Test
    void massDeletionGuardBoundaryAllows20AndBlocks21Over50Percent() {
        // 20 orphans out of 20 (100%) -> allowed (threshold is strictly > 20)
        assertThat(runWithOrphans(20, 0).massDeletionGuardTriggered()).isFalse();
        // 21 orphans out of 21 (100%) -> blocked
        assertThat(runWithOrphans(21, 0).massDeletionGuardTriggered()).isTrue();
        // 25 orphans out of 100 (25% <= 50%) -> allowed
        assertThat(runWithOrphans(25, 75).massDeletionGuardTriggered()).isFalse();
    }

    @Test
    void abortsBeforeDeletionOnNullOrFailedDatabaseLookupOrDirectoryFailure() {
        // Case 1: DB throws on second batch
        FileStorageService storage = mock(FileStorageService.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        List<StoredFileEntry> entries = IntStream.range(0, 3)
                .mapToObj(i -> new StoredFileEntry(UUID.randomUUID() + ".pdf", NOW.minus(Duration.ofHours(5))))
                .toList();
        when(storage.listStoredFiles()).thenReturn(entries.stream());
        when(jdbc.query(anyString(), any(PreparedStatementSetter.class), any(RowMapper.class)))
                .thenReturn(List.of())
                .thenThrow(new DataAccessResourceFailureException("connection lost"));

        StorageReconciliationJob job = new StorageReconciliationJob(
                storage, jdbc, props(true, 0.5), meters, true, FIXED_CLOCK, 2);

        ReconciliationReport report = job.reconcile();
        assertThat(report.aborted()).isTrue();
        verify(storage, never()).deleteIfExists(anyString());
        assertThat(meters.counter("documind.storage.reconcile.aborted").count()).isEqualTo(1.0);

        // Case 2: null (incomplete) DB lookup result
        when(storage.listStoredFiles()).thenReturn(entries.stream());
        when(jdbc.query(anyString(), any(PreparedStatementSetter.class), any(RowMapper.class))).thenReturn(null);
        assertThat(job.reconcile().aborted()).isTrue();
        verify(storage, never()).deleteIfExists(anyString());

        // Case 3: directory listing error
        when(storage.listStoredFiles()).thenThrow(new StorageException("io error", new RuntimeException("disk")));
        assertThat(job.reconcile().aborted()).isTrue();
        verify(storage, never()).deleteIfExists(anyString());
    }

    @Test
    void startupRespectsSchedulingFlagAndScheduledAnnotationIsPresent() throws Exception {
        FileStorageService storage = mock(FileStorageService.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        SimpleMeterRegistry meters = new SimpleMeterRegistry();

        StorageReconciliationJob disabled = new StorageReconciliationJob(
                storage, jdbc, props(true, 0.5), meters, false, FIXED_CLOCK, 500);
        disabled.runOnStartup();
        verify(storage, never()).listStoredFiles();

        when(storage.listStoredFiles()).thenReturn(Stream.empty());
        when(storage.listStagedFiles()).thenReturn(Stream.empty());
        stubDocumentRows(jdbc, List.of());
        StorageReconciliationJob enabled = new StorageReconciliationJob(
                storage, jdbc, props(true, 0.5), meters, true, FIXED_CLOCK, 500);
        enabled.runOnStartup();
        verify(storage).listStoredFiles();

        Method scheduled = StorageReconciliationJob.class.getMethod("runScheduledReconciliation");
        assertThat(scheduled.getAnnotation(Scheduled.class)).isNotNull();
    }

    private static ReconciliationReport runWithOrphans(int orphans, int matched) {
        FileStorageService storage = mock(FileStorageService.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        SimpleMeterRegistry meters = new SimpleMeterRegistry();

        List<StoredFileEntry> orphanEntries = IntStream.range(0, orphans)
                .mapToObj(i -> new StoredFileEntry(UUID.randomUUID() + ".pdf", NOW.minus(Duration.ofHours(4))))
                .toList();
        List<StoredFileEntry> keptEntries = IntStream.range(0, matched)
                .mapToObj(i -> new StoredFileEntry(UUID.randomUUID() + ".pdf", NOW.minus(Duration.ofHours(4))))
                .toList();
        List<String> keptKeys = keptEntries.stream().map(StoredFileEntry::key).toList();
        List<StoredFileEntry> allEntries = Stream.concat(orphanEntries.stream(), keptEntries.stream()).toList();

        when(storage.listStoredFiles()).thenReturn(allEntries.stream());
        when(storage.listStagedFiles()).thenReturn(Stream.empty());
        when(storage.exists(anyString())).thenReturn(true);
        when(storage.deleteIfExists(anyString())).thenReturn(true);
        stubExistingKeys(jdbc, keptKeys);
        stubDocumentRows(jdbc, keptKeys);

        StorageReconciliationJob job = new StorageReconciliationJob(
                storage, jdbc, props(true, 0.5), meters, true, FIXED_CLOCK, 500);
        ReconciliationReport report = job.reconcile();
        if (report.massDeletionGuardTriggered()) {
            verify(storage, never()).deleteIfExists(anyString());
            assertThat(meters.counter("documind.storage.reconcile.mass_delete_blocked").count()).isEqualTo(1.0);
        }
        return report;
    }

    private static StorageProperties props(boolean deleteEnabled, double maxRatio) {
        return new StorageProperties("unused", Duration.ofHours(1), Duration.ofHours(1), deleteEnabled, maxRatio);
    }

    @SuppressWarnings("unchecked")
    private static void stubExistingKeys(JdbcTemplate jdbc, List<String> existingKeys) {
        when(jdbc.query(anyString(), any(PreparedStatementSetter.class), any(RowMapper.class)))
                .thenReturn(existingKeys);
    }

    @SuppressWarnings("unchecked")
    private static void stubDocumentRows(JdbcTemplate jdbc, List<String> keys) {
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenAnswer(inv -> {
            RowMapper<Object> mapper = inv.getArgument(1);
            // Build lightweight ResultSet mocks for each row
            List<Object> mapped = new java.util.ArrayList<>();
            for (String key : keys) {
                java.sql.ResultSet rs = mock(java.sql.ResultSet.class);
                when(rs.getObject("id", UUID.class)).thenReturn(UUID.randomUUID());
                when(rs.getString("storage_key")).thenReturn(key);
                mapped.add(mapper.mapRow(rs, mapped.size()));
            }
            return mapped;
        });
    }
}
