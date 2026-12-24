package com.documind.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.documind.common.config.AsyncConfig;
import com.documind.common.config.MdcTaskDecorator;
import com.documind.common.config.ProcessingExecutorProperties;
import com.documind.common.config.SchedulingConfig;
import com.documind.common.web.TraceIdFilter;
import com.documind.rag.AiHttpProperties;
import com.documind.rag.AiProperties;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.ai.retry.autoconfigure.SpringAiRetryProperties;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

class ProcessingConfigValidatorTest {

    @Test
    void validatesDefaultOllamaAndOpenAiLeases() {
        ProcessingConfigValidator ollama = validator("ollama", Duration.ofMinutes(5), Duration.ofSeconds(15),
                Duration.ofSeconds(60), 2, new MockEnvironment());
        assertThatCode(ollama::validate).doesNotThrowAnyException();
        assertThat(ollama.calculateOllamaMaxBatchDuration()).isEqualTo(Duration.ofSeconds(186));

        MockEnvironment openAiEnv = new MockEnvironment()
                .withProperty("spring.ai.openai.embedding.timeout", "60s")
                .withProperty("spring.ai.openai.embedding.max-retries", "2");
        ProcessingConfigValidator openAi = validator("openai", Duration.ofMinutes(5), Duration.ofSeconds(15),
                Duration.ofSeconds(60), 2, openAiEnv);
        assertThatCode(openAi::validate).doesNotThrowAnyException();
        assertThat(openAi.calculateOpenAiMaxBatchDuration()).isEqualTo(Duration.ofSeconds(196));
    }

    @Test
    void rejectsTooShortLeaseForOllamaAndOpenAi() {
        // Ollama: 186s batch + 15s heartbeat = 201s; +20% margin = 241.2s
        ProcessingConfigValidator ollama = validator("ollama", Duration.ofSeconds(240), Duration.ofSeconds(15),
                Duration.ofSeconds(60), 2, new MockEnvironment());
        assertThatThrownBy(ollama::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("PROCESSING_LEASE_DURATION")
                .hasMessageContaining("ollama")
                .hasMessageContaining("PT3M6S");

        // OpenAI: 196s batch (includes 2 * 8s Retry-After cap) + 15s heartbeat = 211s; +20% margin = 253.2s
        MockEnvironment openAiEnv = new MockEnvironment()
                .withProperty("spring.ai.openai.embedding.timeout", "60s")
                .withProperty("spring.ai.openai.embedding.max-retries", "2");
        ProcessingConfigValidator openAi = validator("openai", Duration.ofSeconds(250), Duration.ofSeconds(15),
                Duration.ofSeconds(60), 2, openAiEnv);
        assertThatThrownBy(openAi::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("PROCESSING_LEASE_DURATION")
                .hasMessageContaining("openai")
                .hasMessageContaining("PT3M16S");
    }

    @Test
    void disablesGoogleGenAiForAsyncProcessing() {
        ProcessingConfigValidator gemini = validator("google-genai", Duration.ofMinutes(10), Duration.ofSeconds(15),
                Duration.ofSeconds(60), 2, new MockEnvironment());
        assertThatThrownBy(gemini::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("google-genai")
                .hasMessageContaining("disabled")
                .hasMessageContaining("ollama");
    }

    @Test
    void schedulingConfigHonorsPropertyToggle() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withUserConfiguration(SchedulingConfig.class);

        runner.withPropertyValues("documind.scheduling.enabled=true")
                .run(ctx -> assertThat(ctx.getBeansOfType(ScheduledAnnotationBeanPostProcessor.class)).isNotEmpty());

        runner.withPropertyValues("documind.scheduling.enabled=false")
                .run(ctx -> assertThat(ctx.getBeansOfType(ScheduledAnnotationBeanPostProcessor.class)).isEmpty());
    }

    @Test
    void asyncConfigBuildsBoundedExecutorWithExplicitThreadNames() {
        new ApplicationContextRunner()
                .withUserConfiguration(AsyncPropsConfig.class, AsyncConfig.class)
                .withPropertyValues(
                        "documind.processing.executor.core-pool-size=2",
                        "documind.processing.executor.max-pool-size=4",
                        "documind.processing.executor.queue-capacity=50",
                        "documind.processing.executor.await-termination-seconds=15")
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    ThreadPoolTaskExecutor executor = ctx.getBean(
                            AsyncConfig.DOCUMENT_PROCESSING_EXECUTOR, ThreadPoolTaskExecutor.class);
                    assertThat(executor.getCorePoolSize()).isEqualTo(2);
                    assertThat(executor.getMaxPoolSize()).isEqualTo(4);
                    assertThat(executor.getQueueCapacity()).isEqualTo(50);
                    assertThat(executor.getThreadNamePrefix()).isEqualTo("doc-proc-");
                });
    }

    @Test
    void mdcTaskDecoratorPropagatesTraceIdClearsMdcAndDoesNotPropagateSecurityContext() {
        MdcTaskDecorator decorator = new MdcTaskDecorator();
        MDC.put(TraceIdFilter.MDC_KEY, "trace-async-123");
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("user-a", "pw", List.of()));

        AtomicReference<String> seenTraceId = new AtomicReference<>();
        AtomicBoolean authSeen = new AtomicBoolean(true);
        try {
            Runnable decorated = decorator.decorate(() -> {
                seenTraceId.set(MDC.get(TraceIdFilter.MDC_KEY));
                authSeen.set(SecurityContextHolder.getContext().getAuthentication() != null);
                throw new IllegalStateException("boom");
            });

            // Simulate a clean worker thread with leftover stale MDC
            SecurityContextHolder.clearContext();
            MDC.put("stale", "should-be-cleared");

            assertThatThrownBy(decorated::run).isInstanceOf(IllegalStateException.class);
            assertThat(seenTraceId.get()).isEqualTo("trace-async-123");
            assertThat(authSeen.get()).isFalse();
            assertThat(MDC.getCopyOfContextMap()).isNullOrEmpty();
        } finally {
            MDC.clear();
            SecurityContextHolder.clearContext();
        }
    }

    private static ProcessingConfigValidator validator(String provider, Duration lease, Duration heartbeatInterval,
            Duration overallTimeout, int maxRetries, MockEnvironment env) {
        ProcessingProperties processingProps = new ProcessingProperties(
                lease, heartbeatInterval, 3, Duration.ofMinutes(30), Duration.ofSeconds(60), Duration.ofMinutes(2));
        AiProperties aiProps = new AiProperties("ollama", provider);
        AiHttpProperties httpProps = new AiHttpProperties(Duration.ofSeconds(10), overallTimeout, overallTimeout);
        SpringAiRetryProperties retryProps = new SpringAiRetryProperties();
        retryProps.setMaxAttempts(maxRetries);
        retryProps.getBackoff().setInitialInterval(Duration.ofSeconds(2));
        retryProps.getBackoff().setMultiplier(2);
        retryProps.getBackoff().setMaxInterval(Duration.ofSeconds(10));

        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("retryProps", retryProps);
        return new ProcessingConfigValidator(processingProps, aiProps, httpProps,
                beanFactory.getBeanProvider(SpringAiRetryProperties.class), env);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(ProcessingExecutorProperties.class)
    static class AsyncPropsConfig {
    }
}
