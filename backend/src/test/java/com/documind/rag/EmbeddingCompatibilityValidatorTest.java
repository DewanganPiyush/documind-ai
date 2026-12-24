package com.documind.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.embedding.EmbeddingModel;

/** Unit tests for the startup embedding validation (L1/L2) and retry behaviour. */
class EmbeddingCompatibilityValidatorTest {

    private final EmbeddingModel model = mock(EmbeddingModel.class);
    private final EmbeddingProfileRepository repository = mock(EmbeddingProfileRepository.class);
    private final ModelRevisionResolver resolver = mock(ModelRevisionResolver.class);
    private final List<Duration> sleeps = new ArrayList<>();

    @BeforeEach
    void setUp() {
        when(repository.embeddingColumnType()).thenReturn("vector(768)");
        when(resolver.resolve("ollama", "nomic-embed-text")).thenReturn(Optional.of("sha256:abc"));
        when(repository.findOrCreate(org.mockito.ArgumentMatchers.any()))
                .thenAnswer(inv -> ((EmbeddingProfile) inv.getArgument(0)).withId(42));
    }

    @Test
    void resolvesProfileWithNormalisedPrefixesAndVersions() {
        when(model.embed(anyString())).thenReturn(vector(768, 0.1f));

        ActiveEmbeddingProfile active = validator(768, "search_document: ", "").validateAndResolve();

        ArgumentCaptor<EmbeddingProfile> captor = ArgumentCaptor.forClass(EmbeddingProfile.class);
        verify(repository).findOrCreate(captor.capture());
        EmbeddingProfile candidate = captor.getValue();
        assertThat(candidate.provider()).isEqualTo("ollama");
        assertThat(candidate.modelRevision()).isEqualTo("sha256:abc");
        assertThat(candidate.documentPrefix()).isEqualTo("search_document: ");
        assertThat(candidate.queryPrefix()).as("empty prefix is stored as NULL").isNull();
        assertThat(candidate.documentPreprocessingVersion()).isEqualTo("doc-v1");
        assertThat(candidate.queryPreprocessingVersion()).isEqualTo("query-v1");
        assertThat(active.id()).isEqualTo(42);
    }

    @Test
    void schemaDimensionMismatchFailsWithoutCallingTheModel() {
        assertThatThrownBy(() -> validator(1024, null, null).validateAndResolve())
                .isInstanceOf(EmbeddingConfigurationException.class)
                .hasMessageContaining("vector(768)")
                .hasMessageContaining("EMBEDDING_DIMENSIONS=1024");
        verify(model, times(0)).embed(anyString());
    }

    @Test
    void probeWithWrongDimensionsFailsImmediately() {
        when(model.embed(anyString())).thenReturn(vector(512, 0.1f));

        assertThatThrownBy(() -> validator(768, null, null).validateAndResolve())
                .isInstanceOf(EmbeddingConfigurationException.class)
                .hasMessageContaining("returned 512 dimensions, but 768 are configured");
        assertThat(sleeps).isEmpty();
    }

    @Test
    void allZeroOrNonFiniteVectorsAreRejected() {
        when(model.embed(anyString())).thenReturn(vector(768, 0f));
        assertThatThrownBy(() -> validator(768, null, null).validateAndResolve())
                .hasMessageContaining("all-zero");

        float[] withNaN = vector(768, 0.1f);
        withNaN[3] = Float.NaN;
        when(model.embed(anyString())).thenReturn(withNaN);
        assertThatThrownBy(() -> validator(768, null, null).validateAndResolve())
                .hasMessageContaining("non-finite");
    }

    @Test
    void transientFailuresAreRetriedWithExponentialBackoff() {
        when(model.embed(anyString()))
                .thenThrow(new RuntimeException("connection refused"))
                .thenThrow(new RuntimeException("connection refused"))
                .thenReturn(vector(768, 0.2f));

        validator(768, null, null).validateAndResolve();

        assertThat(sleeps).containsExactly(Duration.ofMillis(10), Duration.ofMillis(20));
    }

    @Test
    void providerStillDownAfterAllAttemptsFailsStartup() {
        when(model.embed(anyString())).thenThrow(new RuntimeException("connection refused"));

        assertThatThrownBy(() -> validator(768, null, null).validateAndResolve())
                .isInstanceOf(EmbeddingConfigurationException.class)
                .hasMessageContaining("Embedding probe against embedding provider 'ollama' failed after 3 attempt(s)");
        verify(model, times(3)).embed(anyString());
    }

    @Test
    void missingOllamaModelIsAConfigurationErrorAndNotRetried() {
        when(resolver.resolve("ollama", "nomic-embed-text"))
                .thenThrow(new EmbeddingConfigurationException("model is not available"));

        assertThatThrownBy(() -> validator(768, null, null).validateAndResolve())
                .hasMessageContaining("not available");
        assertThat(sleeps).isEmpty();
    }

    private EmbeddingCompatibilityValidator validator(int dimensions, String docPrefix, String queryPrefix) {
        return new EmbeddingCompatibilityValidator(model, repository, resolver,
                new AiProperties("ollama", "ollama"),
                new EmbeddingProperties("nomic-embed-text", dimensions, docPrefix, queryPrefix, 32,
                        new EmbeddingProperties.Probe(3, Duration.ofMillis(10))),
                sleeps::add);
    }

    private static float[] vector(int size, float value) {
        float[] v = new float[size];
        java.util.Arrays.fill(v, value);
        return v;
    }
}
