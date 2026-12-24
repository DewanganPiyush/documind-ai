package com.documind.document;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Local document storage and reconciliation settings (docs/architecture.md, §3.6 and §7).
 *
 * @param path                 filesystem root containing {@code files/} and {@code tmp/}
 * @param reconcileInterval    delay between storage reconciliation runs
 * @param orphanGracePeriod    minimum age before an orphan or temp file is eligible for deletion
 * @param orphanDeleteEnabled  when {@code false}, reconciliation only reports orphans (dry run)
 * @param orphanMaxDeleteRatio mass-deletion guard ratio (0.0 to 1.0)
 */
@Validated
@ConfigurationProperties(prefix = "documind.storage")
public record StorageProperties(
        @NotBlank String path,
        @NotNull Duration reconcileInterval,
        @NotNull Duration orphanGracePeriod,
        boolean orphanDeleteEnabled,
        @DecimalMin("0.0") @DecimalMax("1.0") double orphanMaxDeleteRatio) {

    @AssertTrue(message = "Storage reconcileInterval must be positive")
    public boolean isReconcileIntervalPositive() {
        return reconcileInterval == null || (!reconcileInterval.isZero() && !reconcileInterval.isNegative());
    }

    @AssertTrue(message = "Storage orphanGracePeriod must be positive")
    public boolean isOrphanGracePeriodPositive() {
        return orphanGracePeriod == null || (!orphanGracePeriod.isZero() && !orphanGracePeriod.isNegative());
    }
}
