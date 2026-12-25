package com.documind.ingestion;

import static org.assertj.core.api.Assertions.assertThat;

import com.documind.rag.AiHttpProperties;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import java.time.Duration;
import java.util.Set;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ProcessingAndHttpPropertiesValidationTest {

    private static ValidatorFactory validatorFactory;
    private static Validator validator;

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
    void processingPropertiesActiveConstraintsValidateBoundsAndNullGuards() {
        ProcessingProperties valid = new ProcessingProperties(
                Duration.ofMinutes(5), Duration.ofSeconds(15), 3,
                Duration.ofMinutes(30), Duration.ofSeconds(60), Duration.ofMinutes(2));
        assertThat(validator.validate(valid)).isEmpty();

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

        ProcessingProperties withNulls = new ProcessingProperties(null, null, 3, null, null, null);
        assertThat(withNulls.isHeartbeatShorterThanLease()).isTrue();
        assertThat(withNulls.isLeaseShorterThanMaxDuration()).isTrue();
        assertThat(validator.validate(withNulls)).hasSize(5);
    }

    @Test
    void processingPropertiesAreDurationsPositivePredicateBehavior() {
        // NOTE: Jakarta Bean Validation only invokes @AssertTrue on is*/get* methods.
        // Because `areDurationsPositive()` uses the `are*` prefix, Hibernate Validator silently ignores it.
        // Keep production code untouched in CP1 and flag for a dedicated follow-up fix.
        ProcessingProperties valid = new ProcessingProperties(
                Duration.ofMinutes(5), Duration.ofSeconds(15), 3,
                Duration.ofMinutes(30), Duration.ofSeconds(60), Duration.ofMinutes(2));
        ProcessingProperties zeroLease = new ProcessingProperties(
                Duration.ZERO, Duration.ofSeconds(15), 3,
                Duration.ofMinutes(30), Duration.ofSeconds(60), Duration.ofMinutes(2));
        ProcessingProperties negativeRecovery = new ProcessingProperties(
                Duration.ofMinutes(5), Duration.ofSeconds(15), 3,
                Duration.ofMinutes(30), Duration.ofSeconds(-1), Duration.ofMinutes(2));
        ProcessingProperties withNulls = new ProcessingProperties(null, null, 3, null, null, null);

        assertThat(valid.areDurationsPositive()).isTrue();
        assertThat(withNulls.areDurationsPositive()).isTrue();
        assertThat(zeroLease.areDurationsPositive()).isFalse();
        assertThat(negativeRecovery.areDurationsPositive()).isFalse();
    }

    @Test
    void aiHttpPropertiesActiveConstraintsValidateConnectTimeoutRangeAndNullGuards() {
        AiHttpProperties valid = new AiHttpProperties(
                Duration.ofSeconds(10), Duration.ofSeconds(60), Duration.ofSeconds(60));
        assertThat(validator.validate(valid)).isEmpty();

        AiHttpProperties tooLargeConnect = new AiHttpProperties(
                Duration.ofDays(30), Duration.ofSeconds(60), Duration.ofSeconds(60));
        assertThat(messages(validator.validate(tooLargeConnect)))
                .contains("connectTimeout must not exceed Integer.MAX_VALUE milliseconds");

        AiHttpProperties overflowingConnect = new AiHttpProperties(
                Duration.ofSeconds(Long.MAX_VALUE / 2), Duration.ofSeconds(60), Duration.ofSeconds(60));
        assertThat(overflowingConnect.isConnectTimeoutInRange()).isFalse();

        AiHttpProperties withNulls = new AiHttpProperties(null, null, null);
        assertThat(withNulls.isConnectTimeoutInRange()).isTrue();
        assertThat(validator.validate(withNulls)).hasSize(3);
    }

    @Test
    void aiHttpPropertiesAreTimeoutsPositivePredicateBehavior() {
        // NOTE: Jakarta Bean Validation only invokes @AssertTrue on is*/get* methods.
        // Because `areTimeoutsPositive()` uses the `are*` prefix, Hibernate Validator silently ignores it.
        // Keep production code untouched in CP1 and flag for a dedicated follow-up fix.
        AiHttpProperties valid = new AiHttpProperties(
                Duration.ofSeconds(10), Duration.ofSeconds(60), Duration.ofSeconds(60));
        AiHttpProperties negativeRead = new AiHttpProperties(
                Duration.ofSeconds(10), Duration.ofMillis(-1), Duration.ofSeconds(60));
        AiHttpProperties zeroOverall = new AiHttpProperties(
                Duration.ofSeconds(10), Duration.ofSeconds(60), Duration.ZERO);
        AiHttpProperties withNulls = new AiHttpProperties(null, null, null);

        assertThat(valid.areTimeoutsPositive()).isTrue();
        assertThat(withNulls.areTimeoutsPositive()).isTrue();
        assertThat(negativeRead.areTimeoutsPositive()).isFalse();
        assertThat(zeroOverall.areTimeoutsPositive()).isFalse();
    }

    private static <T> Set<String> messages(Set<ConstraintViolation<T>> violations) {
        return violations.stream()
                .map(ConstraintViolation::getMessage)
                .collect(java.util.stream.Collectors.toSet());
    }
}
