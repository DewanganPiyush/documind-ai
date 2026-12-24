package com.documind.rag;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class RagPropertiesValidationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PropsConfig.class);

    @Test
    void acceptsValidConfiguration() {
        runner.withPropertyValues(
                        "documind.rag.top-k=5",
                        "documind.rag.similarity-threshold=0.55",
                        "documind.rag.max-context-chars=8000",
                        "documind.rag.max-history-messages=4",
                        "documind.rag.require-citations=true",
                        "documind.rag.snippet-max-chars=300",
                        "documind.rag.chat-max-retries=1",
                        "documind.rag.chat-retry-backoff=1s",
                        "documind.rag.canary-token=CANARY_TEST")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    RagProperties props = context.getBean(RagProperties.class);
                    assertThat(props.topK()).isEqualTo(5);
                    assertThat(props.similarityThreshold()).isEqualTo(0.55);
                    assertThat(props.maxContextChars()).isEqualTo(8000);
                    assertThat(props.maxHistoryMessages()).isEqualTo(4);
                    assertThat(props.requireCitations()).isTrue();
                    assertThat(props.snippetMaxChars()).isEqualTo(300);
                    assertThat(props.chatMaxRetries()).isEqualTo(1);
                    assertThat(props.chatRetryBackoff()).isEqualTo(Duration.ofSeconds(1));
                    assertThat(props.canaryToken()).isEqualTo("CANARY_TEST");
                    assertThat(props.toString()).doesNotContain("CANARY_TEST");
                });
    }

    @Test
    void rejectsOutOfRangeAndBlankValues() {
        assertInvalid("documind.rag.top-k=0");
        assertInvalid("documind.rag.top-k=21");
        assertInvalid("documind.rag.similarity-threshold=-0.01");
        assertInvalid("documind.rag.similarity-threshold=1.01");
        assertInvalid("documind.rag.max-context-chars=100");
        assertInvalid("documind.rag.max-history-messages=-1");
        assertInvalid("documind.rag.max-history-messages=21");
        assertInvalid("documind.rag.snippet-max-chars=10");
        assertInvalid("documind.rag.chat-max-retries=-1");
        assertInvalid("documind.rag.chat-max-retries=4");
        assertInvalid("documind.rag.chat-retry-backoff=0s");
        assertInvalid("documind.rag.chat-retry-backoff=-1s");
        assertInvalid("documind.rag.canary-token=   ");
    }

    private void assertInvalid(String override) {
        runner.withPropertyValues(
                        "documind.rag.top-k=5",
                        "documind.rag.similarity-threshold=0.55",
                        "documind.rag.max-context-chars=8000",
                        "documind.rag.max-history-messages=4",
                        "documind.rag.require-citations=true",
                        "documind.rag.snippet-max-chars=300",
                        "documind.rag.chat-max-retries=1",
                        "documind.rag.chat-retry-backoff=1s",
                        "documind.rag.canary-token=CANARY_TEST",
                        override)
                .run(context -> assertThat(context)
                        .as("expected failure for %s", override)
                        .hasFailed());
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(RagProperties.class)
    static class PropsConfig {
    }
}
