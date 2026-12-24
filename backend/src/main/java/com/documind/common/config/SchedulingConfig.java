package com.documind.common.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Enables Spring scheduling unless {@code documind.scheduling.enabled=false} (used in deterministic
 * integration tests so recovery runs only when explicitly invoked).
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "documind.scheduling.enabled", havingValue = "true", matchIfMissing = true)
public class SchedulingConfig {
}
