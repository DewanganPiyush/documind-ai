package com.documind.user;

import static com.documind.support.TestData.uniqueEmail;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.documind.DocuMindApplication;
import com.documind.rag.ModelRevisionResolver;
import com.documind.support.AbstractIntegrationTest;
import com.documind.support.FakeEmbeddingModel;
import com.documind.support.TestcontainersConfiguration;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.sql.SQLException;
import java.util.Optional;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataIntegrityViolationException;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Verifies real full-application startup behaviour for {@link AdminSeeder}: unrelated integrity violations and
 * half-configured settings fail startup, whereas the expected {@code uk_users_email} race does not.
 */
@Testcontainers
class AdminSeedingStartupFailureIT {

    private static final String ADMIN_PASSWORD = "AdminStr0ngPass!";

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse(TestcontainersConfiguration.PGVECTOR_IMAGE).asCompatibleSubstituteFor("postgres"));

    @TestConfiguration(proxyBeanMethods = false)
    static class OfflineAiConfig {

        @Bean
        EmbeddingModel fakeEmbeddingModel() {
            return new FakeEmbeddingModel(768);
        }

        @Bean
        @Primary
        ModelRevisionResolver fakeModelRevisionResolver() {
            return (provider, model) -> "ollama".equals(provider)
                    ? Optional.of(TestcontainersConfiguration.FAKE_REVISION)
                    : Optional.empty();
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class UnrelatedIntegrityFailureConfig {

        static final DataIntegrityViolationException FAILURE = new DataIntegrityViolationException(
                "unrelated check violation",
                new ConstraintViolationException("check failed", new SQLException("check failed", "23514"),
                        "ck_users_role"));

        @Bean
        @Primary
        AdminAccountCreator failingAdminAccountCreator(UserRepository users) {
            return new AdminAccountCreator(users) {
                @Override
                public User create(String normalisedEmail, String passwordHash) {
                    throw FAILURE;
                }
            };
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class DuplicateEmailRaceConfig {

        @Bean
        @Primary
        AdminAccountCreator racingAdminAccountCreator(UserRepository users) {
            return new AdminAccountCreator(users) {
                @Override
                public User create(String normalisedEmail, String passwordHash) {
                    throw new DataIntegrityViolationException(
                            "duplicate email",
                            new ConstraintViolationException("duplicate", new SQLException("duplicate", "23505"),
                                    "uk_users_email"));
                }
            };
        }
    }

    @Test
    void unrelatedDatabaseIntegrityErrorFailsApplicationStartup() {
        assertThatThrownBy(() -> startApp(UnrelatedIntegrityFailureConfig.class, uniqueEmail(), ADMIN_PASSWORD).close())
                .isSameAs(UnrelatedIntegrityFailureConfig.FAILURE);
    }

    @Test
    void duplicateEmailRaceDoesNotFailApplicationStartup() {
        try (ConfigurableApplicationContext context = startApp(DuplicateEmailRaceConfig.class,
                uniqueEmail(), ADMIN_PASSWORD)) {
            assertThat(context.isRunning()).isTrue();
        }
    }

    @Test
    void halfConfiguredAdminSeedingFailsApplicationStartupWithoutLeakingValue() {
        String configuredEmail = "secret-half@example.com";

        assertThatThrownBy(() -> startApp(null, configuredEmail, "").close())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ADMIN_PASSWORD")
                .satisfies(e -> assertThat(fullStackTrace(e)).doesNotContain(configuredEmail));
    }

    private static ConfigurableApplicationContext startApp(Class<?> overrideConfig, String adminEmail,
            String adminPassword) {
        SpringApplicationBuilder builder = new SpringApplicationBuilder(DocuMindApplication.class,
                OfflineAiConfig.class);
        if (overrideConfig != null) {
            builder.sources(overrideConfig);
        }
        // Pass as command-line args so they take precedence over application.yml (defaultProperties do not).
        return builder.run(
                "--server.port=0",
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--spring.ai.model.embedding=none",
                "--documind.ai.validation.enabled=false",
                "--documind.security.jwt.secret=" + AbstractIntegrationTest.TEST_JWT_SECRET,
                "--documind.admin.email=" + adminEmail,
                "--documind.admin.password=" + adminPassword);
    }

    private static String fullStackTrace(Throwable failure) {
        StringWriter out = new StringWriter();
        failure.printStackTrace(new PrintWriter(out));
        return out.toString();
    }
}
