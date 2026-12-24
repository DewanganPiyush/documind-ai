package com.documind.document;

import static org.assertj.core.api.Assertions.assertThat;

import com.documind.document.StorageReconciliationJob.ReconciliationReport;
import com.documind.document.storage.FileStorageService;
import com.documind.document.storage.StagedUpload;
import com.documind.rag.ModelRevisionResolver;
import com.documind.support.AbstractIntegrationTest;
import com.documind.support.FakeEmbeddingModel;
import com.documind.user.Role;
import com.documind.user.User;
import com.documind.user.UserRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Storage reconciliation fail-safe integration tests (Testing Strategy #19 and #21 scenarios R1–R3) using a
 * dedicated PostgreSQL container so pausing Postgres never impacts other integration tests.
 */
@Testcontainers
@SpringBootTest(properties = {
        "spring.ai.model.embedding=none",
        "documind.ai.validation.enabled=false",
        "documind.scheduling.enabled=false",
        "documind.security.jwt.secret=" + AbstractIntegrationTest.TEST_JWT_SECRET,
        "spring.datasource.hikari.connection-timeout=1500",
        "spring.datasource.hikari.maximum-pool-size=4"
})
@Import(StorageReconciliationIT.TestAiConfig.class)
class StorageReconciliationIT {

    private static final String HASH = "$2a$10$abcdefghijklmnopqrstuuJ8tSxk0X1P0.mm4M8m2Wn8Vd3w2bF1e";
    private static Path testStorageRoot;

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse("pgvector/pgvector:1.0.0-pg17").asCompatibleSubstituteFor("postgres"));

    @Autowired
    FileStorageService fileStorage;

    @Autowired
    DocumentRepository documents;

    @Autowired
    UserRepository users;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    DataSource dataSource;

    @Autowired
    MeterRegistry meterRegistry;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws IOException {
        testStorageRoot = Files.createTempDirectory("documind-reconcile-it-");
        registry.add("documind.storage.path", () -> testStorageRoot.toString());
        registry.add("spring.datasource.hikari.data-source-properties.socketTimeout", () -> "2");
        registry.add("spring.datasource.hikari.data-source-properties.connectTimeout", () -> "2");
    }

    @AfterAll
    static void cleanupStorage() throws IOException {
        if (testStorageRoot != null && Files.exists(testStorageRoot)) {
            try (Stream<Path> paths = Files.walk(testStorageRoot)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException ignored) {
                        // Best-effort cleanup
                    }
                });
            }
        }
    }

    @BeforeEach
    void resetState() throws IOException {
        jdbc.execute("DELETE FROM documents");
        clearDirectory(testStorageRoot.resolve("files"));
        clearDirectory(testStorageRoot.resolve("tmp"));
    }

    @Test
    void reconcilesOrphansTempFilesMissingFilesDryRunAndIsIdempotent() throws Exception {
        User owner = saveUser();
        String keptKey = storePdf("kept", Duration.ofHours(3));
        documents.saveAndFlush(Document.newUploaded(
                owner.getId(), "kept.pdf", keptKey, "application/pdf", 64, "a".repeat(64)));

        String missingKey = UUID.randomUUID() + ".pdf";
        Document missingDoc = documents.saveAndFlush(Document.newUploaded(
                owner.getId(), "missing.pdf", missingKey, "application/pdf", 64, "b".repeat(64)));

        String agedOrphan = storePdf("aged-orphan", Duration.ofHours(2));
        String youngOrphan = storePdf("young-orphan", Duration.ofMinutes(10));
        String staleTemp = storeTemp("stale-temp", Duration.ofHours(2));
        String youngTemp = storeTemp("young-temp", Duration.ofMinutes(5));

        // Dry run deletes nothing
        StorageReconciliationJob dryRunJob = reconciler(jdbc, false, 0.5, 500, false);
        ReconciliationReport dryReport = dryRunJob.reconcile();
        assertThat(dryReport.dryRun()).isTrue();
        assertThat(dryReport.orphansFound()).isEqualTo(1);
        assertThat(dryReport.orphansDeleted()).isZero();
        assertThat(dryReport.staleTempFound()).isEqualTo(1);
        assertThat(dryReport.staleTempDeleted()).isZero();
        assertThat(dryReport.missingFiles()).isEqualTo(1);
        assertThat(fileStorage.exists(agedOrphan)).isTrue();
        assertThat(Files.exists(testStorageRoot.resolve("tmp").resolve(staleTemp))).isTrue();

        // Real run deletes only aged orphan and stale temp
        StorageReconciliationJob realJob = reconciler(jdbc, true, 0.5, 500, false);
        ReconciliationReport report = realJob.reconcile();
        assertThat(report.orphansDeleted()).isEqualTo(1);
        assertThat(report.staleTempDeleted()).isEqualTo(1);
        assertThat(report.graceProtectedOrphans()).isEqualTo(1);
        assertThat(report.missingFiles()).isEqualTo(1);
        assertThat(fileStorage.exists(agedOrphan)).isFalse();
        assertThat(fileStorage.exists(youngOrphan)).isTrue();
        assertThat(fileStorage.exists(keptKey)).isTrue();
        assertThat(Files.exists(testStorageRoot.resolve("tmp").resolve(staleTemp))).isFalse();
        assertThat(Files.exists(testStorageRoot.resolve("tmp").resolve(youngTemp))).isTrue();
        assertThat(documents.existsByIdAndUserId(missingDoc.getId(), owner.getId())).isTrue();

        // Repeated run is idempotent
        ReconciliationReport second = realJob.reconcile();
        assertThat(second.orphansFound()).isZero();
        assertThat(second.orphansDeleted()).isZero();
        assertThat(second.staleTempDeleted()).isZero();
    }

    @Test
    void r1DatabaseUnavailableAbortsWithoutDeletingAnyFile() throws Exception {
        String agedOrphan = storePdf("r1-orphan", Duration.ofHours(3));
        double abortedBefore = meterRegistry.counter("documind.storage.reconcile.aborted").count();
        String containerId = POSTGRES.getContainerId();
        boolean paused = false;
        try {
            POSTGRES.getDockerClient().pauseContainerCmd(containerId).exec();
            paused = true;

            StorageReconciliationJob job = reconciler(jdbc, true, 0.5, 500, false);
            ReconciliationReport report = job.reconcile();

            assertThat(report.aborted()).isTrue();
            assertThat(report.orphansDeleted()).isZero();
            assertThat(fileStorage.exists(agedOrphan)).isTrue();
            assertThat(meterRegistry.counter("documind.storage.reconcile.aborted").count())
                    .isEqualTo(abortedBefore + 1.0);
        } finally {
            if (paused) {
                POSTGRES.getDockerClient().unpauseContainerCmd(containerId).exec();
            }
        }

        // After unpausing, the next reconciliation run succeeds cleanly.
        ReconciliationReport afterRecovery = reconciler(jdbc, true, 0.5, 500, false).reconcile();
        assertThat(afterRecovery.aborted()).isFalse();
        assertThat(afterRecovery.orphansDeleted()).isEqualTo(1);
        assertThat(fileStorage.exists(agedOrphan)).isFalse();
    }

    @Test
    void r2MidRunLookupFailureAbortsBeforeDeletingBatchOneCandidates() throws Exception {
        for (int i = 0; i < 5; i++) {
            storePdf("r2-orphan-" + i, Duration.ofHours(3));
        }
        double abortedBefore = meterRegistry.counter("documind.storage.reconcile.aborted").count();
        AtomicInteger batchCalls = new AtomicInteger();
        JdbcTemplate failingOnSecondBatch = new JdbcTemplate(dataSource) {
            @Override
            public <T> List<T> query(String sql, PreparedStatementSetter pss, RowMapper<T> rowMapper)
                    throws DataAccessException {
                if (batchCalls.incrementAndGet() == 2) {
                    throw new DataAccessResourceFailureException("Simulated mid-run database failure");
                }
                return super.query(sql, pss, rowMapper);
            }
        };

        StorageReconciliationJob job = reconciler(failingOnSecondBatch, true, 0.5, 2, false);
        ReconciliationReport report = job.reconcile();

        assertThat(report.aborted()).isTrue();
        assertThat(report.orphansDeleted()).isZero();
        assertThat(countFiles(testStorageRoot.resolve("files"))).isEqualTo(5);
        assertThat(meterRegistry.counter("documind.storage.reconcile.aborted").count())
                .isEqualTo(abortedBefore + 1.0);
    }

    @Test
    void r3MassDeletionGuardProtectsFilesWhenConnectedToEmptyDatabase() throws Exception {
        for (int i = 0; i < 30; i++) {
            storePdf("r3-orphan-" + i, Duration.ofHours(3));
        }
        double blockedBefore = meterRegistry.counter("documind.storage.reconcile.mass_delete_blocked").count();

        StorageReconciliationJob job = reconciler(jdbc, true, 0.5, 500, false);
        ReconciliationReport report = job.reconcile();

        assertThat(report.massDeletionGuardTriggered()).isTrue();
        assertThat(report.orphansFound()).isEqualTo(30);
        assertThat(report.orphansDeleted()).isZero();
        assertThat(countFiles(testStorageRoot.resolve("files"))).isEqualTo(30);
        assertThat(meterRegistry.counter("documind.storage.reconcile.mass_delete_blocked").count())
                .isEqualTo(blockedBefore + 1.0);
    }

    @Test
    void startupReconciliationRunsOnlyWhenEnabled() throws Exception {
        String agedOrphan = storePdf("startup-orphan", Duration.ofHours(3));

        reconciler(jdbc, true, 0.5, 500, false).runOnStartup();
        assertThat(fileStorage.exists(agedOrphan)).isTrue();

        reconciler(jdbc, true, 0.5, 500, true).runOnStartup();
        assertThat(fileStorage.exists(agedOrphan)).isFalse();
    }

    private StorageReconciliationJob reconciler(
            JdbcTemplate template, boolean deleteEnabled, double maxRatio, int batchSize, boolean startupEnabled) {
        return new StorageReconciliationJob(
                fileStorage,
                template,
                new StorageProperties(
                        testStorageRoot.toString(), Duration.ofHours(1), Duration.ofHours(1),
                        deleteEnabled, maxRatio),
                meterRegistry,
                startupEnabled,
                Clock.systemUTC(),
                batchSize);
    }

    private User saveUser() {
        return users.saveAndFlush(User.newUser(
                "rec-" + UUID.randomUUID() + "@example.com", HASH, "Reconciler", Role.USER));
    }

    private String storePdf(String label, Duration age) throws IOException {
        byte[] bytes = ("%PDF-1.7\n" + label + "-" + UUID.randomUUID() + "\n%%EOF\n")
                .getBytes(StandardCharsets.US_ASCII);
        StagedUpload staged = fileStorage.stagePdf(new ByteArrayInputStream(bytes), 1024 * 1024);
        String key = fileStorage.promote(staged);
        Files.setLastModifiedTime(
                testStorageRoot.resolve("files").resolve(key),
                FileTime.from(Instant.now().minus(age)));
        return key;
    }

    private String storeTemp(String label, Duration age) throws IOException {
        byte[] bytes = ("%PDF-1.7\n" + label + "-" + UUID.randomUUID() + "\n%%EOF\n")
                .getBytes(StandardCharsets.US_ASCII);
        StagedUpload staged = fileStorage.stagePdf(new ByteArrayInputStream(bytes), 1024 * 1024);
        Files.setLastModifiedTime(
                testStorageRoot.resolve("tmp").resolve(staged.stagingId()),
                FileTime.from(Instant.now().minus(age)));
        return staged.stagingId();
    }

    private static long countFiles(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return 0;
        }
        try (Stream<Path> s = Files.list(dir)) {
            return s.count();
        }
    }

    private static void clearDirectory(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> s = Files.list(dir)) {
            s.forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // Best-effort cleanup
                }
            });
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestAiConfig {

        @Bean
        EmbeddingModel fakeEmbeddingModel() {
            return new FakeEmbeddingModel(768);
        }

        @Bean
        @Primary
        ModelRevisionResolver fakeModelRevisionResolver() {
            return (provider, model) -> "ollama".equals(provider) ? Optional.of("sha256:test-revision")
                    : Optional.empty();
        }
    }
}
