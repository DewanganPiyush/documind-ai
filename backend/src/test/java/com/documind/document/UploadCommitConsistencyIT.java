package com.documind.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.documind.document.UploadOutcomeVerifier.Absent;
import com.documind.document.UploadOutcomeVerifier.Committed;
import com.documind.document.UploadOutcomeVerifier.Unknown;
import com.documind.document.dto.DocumentUploadResponse;
import com.documind.rag.ModelRevisionResolver;
import com.documind.support.AbstractIntegrationTest;
import com.documind.support.FakeEmbeddingModel;
import com.documind.user.Role;
import com.documind.user.User;
import com.documind.user.UserRepository;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.MeterRegistry;
import javax.sql.DataSource;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.TransactionSystemException;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Storage and transaction consistency tests (Testing Strategy #19 insert race and #20 scenarios A1–A5)
 * running against a dedicated PostgreSQL container so pausing Postgres never impacts other integration tests.
 */
@Testcontainers
@SpringBootTest(properties = {
        "spring.ai.model.embedding=none",
        "documind.ai.validation.enabled=false",
        "documind.scheduling.enabled=false",
        "documind.security.jwt.secret=" + AbstractIntegrationTest.TEST_JWT_SECRET,
        "spring.datasource.hikari.connection-timeout=1500",
        "spring.datasource.hikari.maximum-pool-size=6"
})
@Import(UploadCommitConsistencyIT.FaultInjectionConfig.class)
class UploadCommitConsistencyIT {

    private static final String HASH = "$2a$10$abcdefghijklmnopqrstuuJ8tSxk0X1P0.mm4M8m2Wn8Vd3w2bF1e";
    private static Path testStorageRoot;

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse("pgvector/pgvector:1.0.0-pg17").asCompatibleSubstituteFor("postgres"));

    @Autowired
    DocumentUploadService uploadService;

    @Autowired
    DocumentRepository documents;

    @Autowired
    UserRepository users;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    DataSource dataSource;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    MeterRegistry meterRegistry;

    @Autowired
    CommitFaultController faultController;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws IOException {
        testStorageRoot = Files.createTempDirectory("documind-consistency-it-");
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
                        // Best-effort cleanup on test exit
                    }
                });
            }
        }
    }

    @BeforeEach
    void resetState() throws IOException {
        faultController.reset();
        jdbc.execute("DELETE FROM documents");
        try (Stream<Path> paths = Files.list(testStorageRoot.resolve("files"))) {
            paths.forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // Ignore
                }
            });
        } catch (IOException ignored) {
            // Directory does not exist yet
        }
    }

    @Test
    void a1CommittedButConfirmationLostKeepsFileAndReturns202Response() throws Exception {
        User owner = saveUser();
        double before = counter("committed");
        faultController.failNextCommitWith(CommitFaultMode.COMMIT_THEN_THROW);

        DocumentUploadResponse response = uploadService.upload(owner.getId(), validTextPdf("a1"), "trace-a1");

        assertThat(response.id()).isNotNull();
        Document completed = awaitTerminalStatus(response.id(), owner.getId());
        assertThat(completed.getStatus()).isEqualTo(DocumentStatus.COMPLETED);
        assertThat(completed.getChunkCount()).isNotNull().isGreaterThanOrEqualTo(1);
        assertThat(countStoredFiles()).isEqualTo(1);
        assertThat(counter("committed")).isEqualTo(before + 1.0);
    }

    @Test
    void a2RolledBackDuringCommitDeletesFileAndThrowsUploadFailed() throws IOException {
        User owner = saveUser();
        double before = counter("absent");
        faultController.failNextCommitWith(CommitFaultMode.ROLLBACK_THEN_THROW, () -> {
            // Simulate HikariCP evicting the broken connection after a SQLState 08006 failure so the
            // verifier opens a genuinely fresh PostgreSQL session.
            if (dataSource instanceof HikariDataSource hikari && hikari.getHikariPoolMXBean() != null) {
                hikari.getHikariPoolMXBean().softEvictConnections();
            }
        });

        assertThatThrownBy(() -> uploadService.upload(owner.getId(), uniquePdf("a2"), "trace-a2"))
                .isInstanceOf(UploadFailedException.class);

        assertThat(documents.count()).isZero();
        assertThat(countStoredFiles()).isZero();
        assertThat(counter("absent")).isEqualTo(before + 1.0);
    }

    @Test
    void a3DatabaseUnavailableDuringVerificationKeepsFileAndThrowsUnknown() throws IOException {
        User owner = saveUser();
        double before = counter("unknown");
        String containerId = POSTGRES.getContainerId();
        AtomicBoolean paused = new AtomicBoolean(false);
        faultController.failNextCommitWith(CommitFaultMode.ROLLBACK_THEN_PAUSE_AND_THROW, () -> {
            POSTGRES.getDockerClient().pauseContainerCmd(containerId).exec();
            paused.set(true);
        });

        try {
            assertThatThrownBy(() -> uploadService.upload(owner.getId(), uniquePdf("a3"), "trace-a3"))
                    .isInstanceOf(UploadOutcomeUnknownException.class);
        } finally {
            if (paused.get()) {
                POSTGRES.getDockerClient().unpauseContainerCmd(containerId).exec();
            }
        }

        assertThat(countStoredFiles()).as("file must be kept when commit outcome is unknown").isEqualTo(1);
        assertThat(counter("unknown")).isEqualTo(before + 1.0);
    }

    @Test
    void a4OpenOriginalTransactionReturnsUnknownUntilRollbackOrCommit() throws Exception {
        User owner = saveUser();
        UploadOutcomeVerifier fastVerifier = new UploadOutcomeVerifier(
                transactionManager, jdbc, documents, meterRegistry,
                List.of(Duration.ofMillis(20), Duration.ofMillis(20)), d -> { });

        // Rollback variant
        String rollbackKey = UUID.randomUUID() + ".pdf";
        try (Connection raw = openRawConnection()) {
            raw.setAutoCommit(false);
            PgSessionIdentity session = captureSession(raw);
            insertRawDocument(raw, owner.getId(), rollbackKey, sha256Hex('r'));

            assertThat(fastVerifier.verify(rollbackKey, session)).isInstanceOf(Unknown.class);

            raw.rollback();
            assertThat(fastVerifier.verify(rollbackKey, session)).isInstanceOf(Absent.class);
        }

        // Commit variant
        String commitKey = UUID.randomUUID() + ".pdf";
        try (Connection raw = openRawConnection()) {
            raw.setAutoCommit(false);
            PgSessionIdentity session = captureSession(raw);
            insertRawDocument(raw, owner.getId(), commitKey, sha256Hex('k'));

            assertThat(fastVerifier.verify(commitKey, session)).isInstanceOf(Unknown.class);

            raw.commit();
            assertThat(fastVerifier.verify(commitKey, session)).isInstanceOf(Committed.class);
        }
    }

    @Test
    void a5ConcurrentDuplicateUploadRaceDeletesLoserFileAndSkipsVerifier() throws Exception {
        User owner = saveUser();
        double committedBefore = counter("committed");
        double absentBefore = counter("absent");
        double unknownBefore = counter("unknown");
        MockMultipartFile racePdf = uniquePdf("race-dual");
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        AtomicReference<DocumentUploadResponse> succeeded = new AtomicReference<>();
        AtomicReference<Throwable> failed = new AtomicReference<>();

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Runnable task = () -> {
                ready.countDown();
                try {
                    go.await();
                    DocumentUploadResponse resp = uploadService.upload(owner.getId(), racePdf, "trace-race");
                    succeeded.set(resp);
                } catch (Throwable t) {
                    failed.set(t);
                }
            };
            Future<?> f1 = pool.submit(task);
            Future<?> f2 = pool.submit(task);
            ready.await();
            go.countDown();
            f1.get();
            f2.get();
        } finally {
            pool.shutdown();
        }

        assertThat(succeeded.get()).isNotNull();
        assertThat(failed.get()).isInstanceOf(DuplicateDocumentException.class);
        DuplicateDocumentException dup = (DuplicateDocumentException) failed.get();
        assertThat(dup.existingDocumentId()).isEqualTo(succeeded.get().id());
        assertThat(documents.count()).isEqualTo(1);
        assertThat(countStoredFiles()).isEqualTo(1);
        assertThat(counter("committed")).isEqualTo(committedBefore);
        assertThat(counter("absent")).isEqualTo(absentBefore);
        assertThat(counter("unknown")).isEqualTo(unknownBefore);
        // Let the winner's background task finish before @BeforeEach clears documents and files.
        awaitTerminalStatus(succeeded.get().id(), owner.getId());
    }

    @Test
    void filesystemWriteFailureCreatesNoDatabaseRow() throws IOException {
        User owner = saveUser();
        Path tmpDir = testStorageRoot.resolve("tmp");
        Files.createDirectories(testStorageRoot);
        if (Files.isDirectory(tmpDir)) {
            try (Stream<Path> s = Files.list(tmpDir)) {
                s.forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException ignored) {
                        // Ignore
                    }
                });
            }
            Files.delete(tmpDir);
        }
        Files.writeString(tmpDir, "blocking-file");
        try {
            assertThatThrownBy(() -> uploadService.upload(owner.getId(), uniquePdf("fs-fail"), "trace-fs"))
                    .isInstanceOf(UploadFailedException.class);
            assertThat(documents.count()).isZero();
        } finally {
            Files.deleteIfExists(tmpDir);
        }
    }

    private User saveUser() {
        return users.saveAndFlush(User.newUser("user-" + UUID.randomUUID() + "@example.com", HASH, "Tester",
                Role.USER));
    }

    private long countStoredFiles() throws IOException {
        Path filesDir = testStorageRoot.resolve("files");
        if (!Files.exists(filesDir)) {
            return 0;
        }
        try (Stream<Path> stream = Files.list(filesDir)) {
            return stream.count();
        }
    }

    private double counter(String outcome) {
        return meterRegistry.counter(UploadOutcomeVerifier.METRIC_NAME, "outcome", outcome).count();
    }

    private Connection openRawConnection() throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private static PgSessionIdentity captureSession(Connection conn) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT pg_backend_pid() AS pid, backend_start FROM pg_stat_activity WHERE pid = pg_backend_pid()");
                ResultSet rs = ps.executeQuery()) {
            rs.next();
            return new PgSessionIdentity(rs.getInt("pid"), rs.getObject("backend_start", OffsetDateTime.class));
        }
    }

    private static void insertRawDocument(Connection conn, UUID userId, String storageKey, String hash)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO documents (user_id, original_filename, storage_key, content_type, size_bytes,
                                       content_hash, status)
                VALUES (?, 'raw.pdf', ?, 'application/pdf', 128, ?, 'UPLOADED')
                """)) {
            ps.setObject(1, userId);
            ps.setString(2, storageKey);
            ps.setString(3, hash);
            ps.executeUpdate();
        }
    }

    private Document awaitTerminalStatus(UUID documentId, UUID userId) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        Document latest = null;
        while (System.nanoTime() < deadline) {
            latest = documents.findByIdAndUserId(documentId, userId).orElse(null);
            if (latest != null && (latest.getStatus() == DocumentStatus.COMPLETED
                    || latest.getStatus() == DocumentStatus.FAILED)) {
                return latest;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("Document " + documentId + " did not reach terminal state; last=" + latest);
    }

    private static MockMultipartFile validTextPdf(String label) throws IOException {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            try (PDPageContentStream content = new PDPageContentStream(doc, page)) {
                content.beginText();
                content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                content.newLineAtOffset(50, 700);
                content.showText("DocuMind commit recovery test " + label + " " + UUID.randomUUID());
                content.endText();
            }
            doc.save(out);
            return new MockMultipartFile("file", label + ".pdf", "application/pdf", out.toByteArray());
        }
    }

    private static MockMultipartFile uniquePdf(String label) {
        byte[] bytes = ("%PDF-1.7\n" + label + "-" + UUID.randomUUID() + "\n%%EOF\n")
                .getBytes(StandardCharsets.US_ASCII);
        return new MockMultipartFile("file", label + ".pdf", "application/pdf", bytes);
    }

    private static String sha256Hex(char ch) {
        return String.valueOf(ch).repeat(64);
    }

    enum CommitFaultMode {
        NONE,
        COMMIT_THEN_THROW,
        ROLLBACK_THEN_THROW,
        ROLLBACK_THEN_PAUSE_AND_THROW
    }

    static class CommitFaultController {
        private final AtomicReference<CommitFaultMode> mode = new AtomicReference<>(CommitFaultMode.NONE);
        private final AtomicReference<Runnable> hook = new AtomicReference<>(() -> { });

        void failNextCommitWith(CommitFaultMode nextMode) {
            failNextCommitWith(nextMode, () -> { });
        }

        void failNextCommitWith(CommitFaultMode nextMode, Runnable afterRollbackHook) {
            this.hook.set(afterRollbackHook);
            this.mode.set(nextMode);
        }

        CommitFaultMode consumeMode() {
            return mode.getAndSet(CommitFaultMode.NONE);
        }

        Runnable consumeHook() {
            return hook.getAndSet(() -> { });
        }

        void reset() {
            mode.set(CommitFaultMode.NONE);
            hook.set(() -> { });
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FaultInjectionConfig {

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

        @Bean
        CommitFaultController commitFaultController() {
            return new CommitFaultController();
        }

        @Bean
        static BeanPostProcessor txManagerWrapper(CommitFaultController controller) {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
                    if (bean instanceof JpaTransactionManager jpaTx) {
                        return new FaultInjectingTransactionManager(jpaTx, controller);
                    }
                    return bean;
                }
            };
        }
    }

    static final class FaultInjectingTransactionManager implements PlatformTransactionManager {

        private final PlatformTransactionManager delegate;
        private final CommitFaultController controller;
        private final java.util.Map<TransactionStatus, Boolean> readOnlyByStatus =
                java.util.Collections.synchronizedMap(new java.util.IdentityHashMap<>());

        FaultInjectingTransactionManager(PlatformTransactionManager delegate, CommitFaultController controller) {
            this.delegate = delegate;
            this.controller = controller;
        }

        @Override
        public TransactionStatus getTransaction(TransactionDefinition definition) throws TransactionException {
            TransactionStatus status = delegate.getTransaction(definition);
            readOnlyByStatus.put(status, definition != null && definition.isReadOnly());
            return status;
        }

        @Override
        public void commit(TransactionStatus status) throws TransactionException {
            boolean readOnly = Boolean.TRUE.equals(readOnlyByStatus.remove(status));
            if (readOnly || !status.isNewTransaction()) {
                // Only fault on the outermost write transaction (the real PostgreSQL COMMIT), never on
                // read-only queries or inner participating repository calls such as saveAndFlush.
                delegate.commit(status);
                return;
            }
            CommitFaultMode mode = controller.consumeMode();
            Runnable hook = controller.consumeHook();
            if (mode == CommitFaultMode.NONE) {
                delegate.commit(status);
                return;
            }
            if (mode == CommitFaultMode.COMMIT_THEN_THROW) {
                delegate.commit(status);
                throw new TransactionSystemException("Simulated lost commit confirmation",
                        new SQLException("Connection reset", "08006"));
            }
            delegate.rollback(status);
            hook.run();
            throw new TransactionSystemException("Simulated commit connection failure after rollback",
                    new SQLException("Connection closed", "08006"));
        }

        @Override
        public void rollback(TransactionStatus status) throws TransactionException {
            readOnlyByStatus.remove(status);
            delegate.rollback(status);
        }
    }
}
