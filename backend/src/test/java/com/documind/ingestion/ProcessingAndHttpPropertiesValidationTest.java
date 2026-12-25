package com.documind.ingestion;

import static org.assertj.core.api.Assertions.assertThat;

import com.documind.rag.AiHttpProperties;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import java.time.Duration;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class ProcessingAndHttpPropertiesValidationTest {

    private static ValidatorFactory validatorFactory;
    private static Validator validator;

    private final ApplicationContextRunner processingRunner = new ApplicationContextRunner()
            .withUserConfiguration(ProcessingPropsConfig.class);
    private final ApplicationContextRunner httpRunner = new ApplicationContextRunner()
            .withUserConfiguration(AiHttpPropsConfig.class);

    @BeforeAll
    static void setUpValidator() {
        validatorFactory = Validation.buildDefaultValidatorFactory();
        validator = validatorFactory.getValidator();
    }

    @AfterAll
    static void closeValidator() {
        if (validatorFactory != null) {
            validatorFactory.close();
        }
    }

    @Test
    void processingPropertiesValidatorEnforcesPositiveDurationsBoundsAndNullGuards() {
        ProcessingProperties valid = new ProcessingProperties(
                Duration.ofMinutes(5), Duration.ofSeconds(15), 3,
                Duration.ofMinutes(30), Duration.ofSeconds(60), Duration.ofMinutes(2));
        assertThat(validator.validate(valid)).isEmpty();

        assertThat(messages(validator.validate(new ProcessingProperties(
                Duration.ZERO, Duration.ofSeconds(15), 3,
                Duration.ofMinutes(30), Duration.ofSeconds(60), Duration.ofMinutes(2)))))
                .contains("All processing durations must be positive");
        assertThat(messages(validator.validate(new ProcessingProperties(
                Duration.ofMinutes(5), Duration.ZERO, 3,
                Duration.ofMinutes(30), Duration.ofSeconds(60), Duration.ofMinutes(2)))))
                .contains("All processing durations must be positive");
        assertThat(messages(validator.validate(new ProcessingProperties(
                Duration.ofMinutes(5), Duration.ofSeconds(15), 3,
                Duration.ofMinutes(-1), Duration.ofSeconds(60), Duration.ofMinutes(2)))))
                .contains("All processing durations must be positive");
        assertThat(messages(validator.validate(new ProcessingProperties(
                Duration.ofMinutes(5), Duration.ofSeconds(15), 3,
                Duration.ofMinutes(30), Duration.ofSeconds(-5), Duration.ofMinutes(2)))))
                .contains("All processing durations must be positive");
        assertThat(messages(validator.validate(new ProcessingProperties(
                Duration.ofMinutes(5), Duration.ofSeconds(15), 3,
                Duration.ofMinutes(30), Duration.ofSeconds(60), Duration.ZERO))))
                .contains("All processing durations must be positive");

        ProcessingProperties heartbeatTooLong = new ProcessingProperties(
                Duration.ofMinutes(5), Duration.ofMinutes(5), 3,
                Duration.ofMinutes(30), Duration.ofSeconds(60), Duration.ofMinutes(2));
        assertThat(messages(validator.validate(heartbeatTooLong)))
                .contains("heartbeatMinInterval must be shorter than leaseDuration");

        ProcessingProperties leaseTooLong = new ProcessingProperties(
                Duration.ofMinutes(30), Duration.ofSeconds(15), 3,
                Duration.ofMinutes(30), Duration.ofSeconds(60), Duration.ofMinutes(2));
        assertThat(messages(validator.validate(leaseTooLong)))
                .contains("leaseDuration must be shorter than maxDuration");

        ProcessingProperties tooManyAttempts = new ProcessingProperties(
                Duration.ofMinutes(5), Duration.ofSeconds(15), 11,
                Duration.ofMinutes(30), Duration.ofSeconds(60), Duration.ofMinutes(2));
        assertThat(validator.validate(tooManyAttempts)).isNotEmpty();

        // Null durations trigger @NotNull only (5 violations), not spurious @AssertTrue failures.
        ProcessingProperties withNulls = new ProcessingProperties(null, null, 3, null, null, null);
        Set<ConstraintViolation<ProcessingProperties>> nullViolations = validator.validate(withNulls);
        assertThat(nullViolations).hasSize(5);
        assertThat(messages(nullViolations))
                .doesNotContain(
                        "All processing durations must be positive",
                        "heartbeatMinInterval must be shorter than leaseDuration",
                        "leaseDuration must be shorter than maxDuration");
    }

    @Test
    void aiHttpPropertiesValidatorEnforcesPositiveTimeoutsRangeAndNullGuards() {
        AiHttpProperties valid = new AiHttpProperties(
                Duration.ofSeconds(10), Duration.ofSeconds(60), Duration.ofSeconds(60));
        assertThat(validator.validate(valid)).isEmpty();

        assertThat(messages(validator.validate(new AiHttpProperties(
                Duration.ZERO, Duration.ofSeconds(60), Duration.ofSeconds(60)))))
                .contains("All AI HTTP timeouts must be strictly positive");
        assertThat(messages(validator.validate(new AiHttpProperties(
                Duration.ofSeconds(10), Duration.ofMillis(-1), Duration.ofSeconds(60)))))
                .contains("All AI HTTP timeouts must be strictly positive");
        assertThat(messages(validator.validate(new AiHttpProperties(
                Duration.ofSeconds(10), Duration.ofSeconds(60), Duration.ZERO))))
                .contains("All AI HTTP timeouts must be strictly positive");

        AiHttpProperties tooLargeConnect = new AiHttpProperties(
                Duration.ofDays(30), Duration.ofSeconds(60), Duration.ofSeconds(60));
        assertThat(messages(validator.validate(tooLargeConnect)))
                .contains("connectTimeout must not exceed Integer.MAX_VALUE milliseconds");

        AiHttpProperties overflowingConnect = new AiHttpProperties(
                Duration.ofSeconds(Long.MAX_VALUE / 2), Duration.ofSeconds(60), Duration.ofSeconds(60));
        assertThat(messages(validator.validate(overflowingConnect)))
                .contains("connectTimeout must not exceed Integer.MAX_VALUE milliseconds");

        // Null timeouts trigger @NotNull only (3 violations), not spurious @AssertTrue failures.
        AiHttpProperties withNulls = new AiHttpProperties(null, null, null);
        Set<ConstraintViolation<AiHttpProperties>> nullViolations = validator.validate(withNulls);
        assertThat(nullViolations).hasSize(3);
        assertThat(messages(nullViolations))
                .doesNotContain(
                        "All AI HTTP timeouts must be strictly positive",
                        "connectTimeout must not exceed Integer.MAX_VALUE milliseconds");
    }

    @Test
    void springContextFailsStartupForInvalidProcessingProperties() {
        processingRunner.withPropertyValues(
                        "documind.processing.lease-duration=5m",
                        "documind.processing.heartbeat-min-interval=15s",
                        "documind.processing.max-attempts=3",
                        "documind.processing.max-duration=30m",
                        "documind.processing.recovery-interval=60s",
                        "documind.processing.stale-upload-age=2m")
                .run(context -> assertThat(context).hasNotFailed());

        assertInvalidProcessing("documind.processing.lease-duration=0s");
        assertInvalidProcessing("documind.processing.heartbeat-min-interval=-1s");
        assertInvalidProcessing("documind.processing.recovery-interval=-5s");
        assertInvalidProcessing("documind.processing.stale-upload-age=0s");
    }

    @Test
    void springContextFailsStartupForInvalidAiHttpProperties() {
        httpRunner.withPropertyValues(
                        "documind.ai.http.connect-timeout=10s",
                        "documind.ai.http.read-timeout=60s",
                        "documind.ai.http.overall-timeout=60s")
                .run(context -> assertThat(context).hasNotFailed());

        assertInvalidHttp("documind.ai.http.connect-timeout=0s");
        assertInvalidHttp("documind.ai.http.read-timeout=-1s");
        assertInvalidHttp("documind.ai.http.overall-timeout=0s");
        assertInvalidHttp("documind.ai.http.connect-timeout=30d");
    }

    private void assertInvalidProcessing(String override) {
        processingRunner.withPropertyValues(
                        "documind.processing.lease-duration=5m",
                        "documind.processing.heartbeat-min-interval=15s",
                        "documind.processing.max-attempts=3",
                        "documind.processing.max-duration=30m",
                        "documind.processing.recovery-interval=60s",
                        "documind.processing.stale-upload-age=2m",
                        override)
                .run(context -> assertThat(context)
                        .as("expected startup failure for %s", override)
                        .hasFailed());
    }

    private void assertInvalidHttp(String override) {
        httpRunner.withPropertyValues(
                        "documind.ai.http.connect-timeout=10s",
                        "documind.ai.http.read-timeout=60s",
                        "documind.ai.http.overall-timeout=60s",
                        override)
                .run(context -> assertThat(context)
                        .as("expected startup failure for %s", override)
                        .hasFailed());
    }

    private static <T> Set<String> messages(Set<ConstraintViolation<T>> violations) {
        return violations.stream()
                .map(ConstraintViolation::getMessage)
                .collect(Collectors.toSet());
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(ProcessingProperties.class)
    static class ProcessingPropsConfig {
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(AiHttpProperties.class)
    static class AiHttpPropsConfig {
    }
}
