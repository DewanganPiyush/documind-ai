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
        "spring.ai.model.embedding=none",
        "documind.ai.validation.enabled=false"
})
@Import(TestcontainersConfiguration.class)
public abstract class AbstractIntegrationTest {
}
