package com.documind.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;

/**
 * Startup validation of {@code JWT_SECRET} (docs/architecture.md §2.5.1, §7): the application must refuse to start
 * with a missing, invalid or too short key, and the failure must never reveal the configured value.
 */
class JwtPropertiesValidationTest {

    /** Base64 of 31 'x' characters: valid Base64, but one byte short. */
    private static final String SECRET_31_BYTES = "eHh4eHh4eHh4eHh4eHh4eHh4eHh4eHh4eHh4eHh4eA==";
    /** Base64 of 32 'y' characters: the minimum. */
    private static final String SECRET_32_BYTES = "eXl5eXl5eXl5eXl5eXl5eXl5eXl5eXl5eXl5eXl5eXk=";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(JwtTestConfiguration.class);

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(JwtProperties.class)
    @Import(JwtConfig.class)
    static class JwtTestConfiguration {
    }

    @Test
    void aMissingSecretStopsStartup() {
        runner.run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("JWT_SECRET is required");
        });
    }

    @Test
    void aBlankSecretStopsStartup() {
        runner.withPropertyValues("documind.security.jwt.secret=   ").run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure())).hasMessageContaining("JWT_SECRET is required");
        });
    }

    @Test
    void anInvalidBase64SecretStopsStartupWithoutRevealingIt() {
        String invalid = "not*valid*base64*but-a-secret-value";

        runner.withPropertyValues("documind.security.jwt.secret=" + invalid).run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure())).hasMessage("JWT_SECRET is not valid Base64");
            assertThat(fullStackTrace(context.getStartupFailure())).doesNotContain(invalid, "but-a-secret");
        });
    }

    @Test
    void aSecretShorterThan32BytesStopsStartupWithoutRevealingIt() {
        runner.withPropertyValues("documind.security.jwt.secret=" + SECRET_31_BYTES).run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()))
                    .hasMessageContaining("JWT_SECRET is too short")
                    .hasMessageContaining("at least 32 bytes")
                    .hasMessageContaining("decodes to 31 bytes");
            assertThat(fullStackTrace(context.getStartupFailure())).doesNotContain(SECRET_31_BYTES);
        });
    }

    @Test
    void aSecretOfExactly32BytesStartsWithTheDocumentedDefaults() {
        runner.withPropertyValues("documind.security.jwt.secret=" + SECRET_32_BYTES).run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(JwtEncoder.class).hasSingleBean(JwtDecoder.class);
            JwtProperties properties = context.getBean(JwtProperties.class);
            assertThat(properties.expiration()).isEqualTo(Duration.ofMinutes(60));
            assertThat(properties.issuer()).isEqualTo("documind");
            assertThat(properties.clockSkew()).isEqualTo(Duration.ofSeconds(30));
        });
    }

    @Test
    void aNonPositiveExpirationStopsStartup() {
        runner.withPropertyValues("documind.security.jwt.secret=" + SECRET_32_BYTES,
                "documind.security.jwt.expiration=0s").run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure())).hasMessageContaining("expiration must be positive");
        });
    }

    @Test
    void thePropertiesNeverPrintTheSecret() {
        JwtProperties properties = new JwtProperties(SECRET_32_BYTES, Duration.ofMinutes(60), "documind",
                Duration.ofSeconds(30));

        assertThat(properties.toString()).doesNotContain(SECRET_32_BYTES).contains("secret=***");
    }

    private static Throwable rootCause(Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return cause;
    }

    private static String fullStackTrace(Throwable failure) {
        StringWriter out = new StringWriter();
        failure.printStackTrace(new PrintWriter(out));
        return out.toString();
    }
}
