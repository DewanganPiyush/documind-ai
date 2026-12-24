package com.documind.support;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/**
 * Base class for integration tests (*IT, run by failsafe during {@code mvn verify}). All subclasses share one
 * cached application context and one database container. Requires a running Docker daemon.
 *
 * <p>The embedding provider is replaced by {@link FakeEmbeddingModel}, so Spring AI's embedding auto-configuration
 * is switched off explicitly ({@code spring.ai.model.embedding=none}); its "missing bean" condition only looks for
 * its own model type, not for any {@code EmbeddingModel}. The provider-selection validator is therefore disabled
 * here; it has its own unit tests ({@code AiProviderConfigValidatorTest}).
 */
@SpringBootTest(properties = {
        "spring.ai.model.chat=none",
        "spring.ai.model.embedding=none",
        "documind.ai.validation.enabled=false",
        "documind.ai.health.ollama-probe-enabled=false",
        "documind.scheduling.enabled=false",
        "documind.security.jwt.secret=" + AbstractIntegrationTest.TEST_JWT_SECRET,
        "documind.storage.path=${java.io.tmpdir}/documind-test-storage"
})
@Import(TestcontainersConfiguration.class)
public abstract class AbstractIntegrationTest {

    /**
     * <b>Test-only</b> JWT signing key (Base64 of a 64-byte ASCII text that says so). Never used outside tests;
     * real environments must set {@code JWT_SECRET}, e.g. from {@code openssl rand -base64 48}.
     */
    public static final String TEST_JWT_SECRET =
            "dGVzdC1vbmx5LWp3dC1zZWNyZXQtZm9yLWludGVncmF0aW9uLXRlc3RzLW5ldmVyLXVzZS1pbi1wcm9kLTAwMQ==";
}
