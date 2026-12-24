package com.documind.document;

import static org.assertj.core.api.Assertions.assertThat;

import com.documind.ingestion.ChunkingProperties;
import com.documind.ingestion.ProcessingProperties;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.unit.DataSize;

/** Bean Validation checks on Phase 3b {@code @ConfigurationProperties} records. */
class DocumentPropertiesValidationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PropsConfig.class)
            .withPropertyValues(
                    "documind.upload.max-file-size=20MB",
                    "documind.upload.max-pages=500",
                    "documind.storage.path=/data/documents",
                    "documind.storage.reconcile-interval=1h",
                    "documind.storage.orphan-grace-period=1h",
                    "documind.storage.orphan-delete-enabled=true",
                    "documind.storage.orphan-max-delete-ratio=0.5",
                    "documind.chunking.size=1000",
                    "documind.chunking.overlap=200",
                    "documind.processing.lease-duration=5m",
                    "documind.processing.heartbeat-min-interval=15s",
                    "documind.processing.max-attempts=3",
                    "documind.processing.max-duration=30m",
                    "documind.processing.recovery-interval=60s",
                    "documind.processing.stale-upload-age=2m");

    @Test
    void bindsValidDefaults() {
        runner.run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx.getBean(UploadProperties.class).maxFileSize()).isEqualTo(DataSize.ofMegabytes(20));
            assertThat(ctx.getBean(UploadProperties.class).maxPages()).isEqualTo(500);
            assertThat(ctx.getBean(StorageProperties.class).orphanMaxDeleteRatio()).isEqualTo(0.5);
            assertThat(ctx.getBean(ChunkingProperties.class)).isEqualTo(new ChunkingProperties(1000, 200));
            assertThat(ctx.getBean(ProcessingProperties.class).leaseDuration()).isEqualTo(Duration.ofMinutes(5));
        });
    }

    @Test
    void rejectsInvalidUploadProperties() {
        runner.withPropertyValues("documind.upload.max-file-size=0B")
                .run(ctx -> assertThat(ctx).hasFailed());
        runner.withPropertyValues("documind.upload.max-pages=0")
                .run(ctx -> assertThat(ctx).hasFailed());
    }

    @Test
    void rejectsInvalidStorageProperties() {
        runner.withPropertyValues("documind.storage.path=   ")
                .run(ctx -> assertThat(ctx).hasFailed());
        runner.withPropertyValues("documind.storage.reconcile-interval=0s")
                .run(ctx -> assertThat(ctx).hasFailed());
        runner.withPropertyValues("documind.storage.orphan-grace-period=-5m")
                .run(ctx -> assertThat(ctx).hasFailed());
        runner.withPropertyValues("documind.storage.orphan-max-delete-ratio=1.1")
                .run(ctx -> assertThat(ctx).hasFailed());
    }

    @Test
    void rejectsInvalidChunkingProperties() {
        runner.withPropertyValues("documind.chunking.size=50")
                .run(ctx -> assertThat(ctx).hasFailed());
        runner.withPropertyValues("documind.chunking.size=500", "documind.chunking.overlap=500")
                .run(ctx -> assertThat(ctx).hasFailed());
        runner.withPropertyValues("documind.chunking.size=500", "documind.chunking.overlap=600")
                .run(ctx -> assertThat(ctx).hasFailed());
    }

    @Test
    void rejectsInvalidProcessingProperties() {
        runner.withPropertyValues(
                        "documind.processing.lease-duration=15s",
                        "documind.processing.heartbeat-min-interval=15s")
                .run(ctx -> assertThat(ctx).hasFailed());
        runner.withPropertyValues(
                        "documind.processing.lease-duration=30m",
                        "documind.processing.max-duration=30m")
                .run(ctx -> assertThat(ctx).hasFailed());
        runner.withPropertyValues("documind.processing.max-attempts=0")
                .run(ctx -> assertThat(ctx).hasFailed());
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties({
            UploadProperties.class,
            StorageProperties.class,
            ChunkingProperties.class,
            ProcessingProperties.class
    })
    static class PropsConfig {
    }
}
