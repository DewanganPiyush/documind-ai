package com.documind.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

class EmbeddingServiceTest {

    private static final int DIMENSIONS = 768;

    private final EmbeddingModel model = mock(EmbeddingModel.class);
    private final List<Duration> sleeps = new ArrayList<>();

    @Test
    void emptyInputReturnsEmptyListWithoutCallingModel() {
        EmbeddingService service = service("ollama", "search_document: ", "search_query: ", 32);

        assertThat(service.embedDocuments(List.of())).isEmpty();
        verifyNoInteractions(model);
    }

    @Test
    void appliesDocumentPrefixAndQueryPrefixFromActiveProfile() {
        EmbeddingService service = service("ollama", "search_document: ", "search_query: ", 32);
        when(model.call(any(EmbeddingRequest.class))).thenAnswer(inv -> {
            EmbeddingRequest req = inv.getArgument(0);
            return responseFor(req.getInstructions());
        });

        List<float[]> docVectors = service.embedDocuments(List.of("alpha", "beta"));
        float[] queryVector = service.embedQuery("gamma");

        ArgumentCaptor<EmbeddingRequest> captor = ArgumentCaptor.forClass(EmbeddingRequest.class);
        verify(model, times(2)).call(captor.capture());
        assertThat(captor.getAllValues().get(0).getInstructions())
                .containsExactly("search_document: alpha", "search_document: beta");
        assertThat(captor.getAllValues().get(1).getInstructions())
                .containsExactly("search_query: gamma");
        assertThat(docVectors).hasSize(2);
        assertThat(docVectors.get(0)).hasSize(DIMENSIONS);
        assertThat(queryVector).hasSize(DIMENSIONS);
    }

    @Test
    void handlesNullAndEmptyPrefixes() {
        EmbeddingService service = service("ollama", null, "", 32);
        when(model.call(any(EmbeddingRequest.class))).thenAnswer(inv -> {
            EmbeddingRequest req = inv.getArgument(0);
            return responseFor(req.getInstructions());
        });

        service.embedDocuments(List.of("plain document"));
        service.embedQuery("plain query");

        ArgumentCaptor<EmbeddingRequest> captor = ArgumentCaptor.forClass(EmbeddingRequest.class);
        verify(model, times(2)).call(captor.capture());
        assertThat(captor.getAllValues().get(0).getInstructions()).containsExactly("plain document");
        assertThat(captor.getAllValues().get(1).getInstructions()).containsExactly("plain query");
    }

    @Test
    void splitsDocumentsIntoBatchesOf32AndPreservesExactOrder() {
        EmbeddingService service = service("ollama", "doc: ", "q: ", 32);
        when(model.call(any(EmbeddingRequest.class))).thenAnswer(inv -> {
            EmbeddingRequest req = inv.getArgument(0);
            List<String> instructions = req.getInstructions();
            List<Embedding> reversed = new ArrayList<>();
            for (int i = instructions.size() - 1; i >= 0; i--) {
                reversed.add(new Embedding(vectorWithMarker(DIMENSIONS, markerFrom(instructions.get(i))), i));
            }
            return new EmbeddingResponse(reversed);
        });

        // 70 inputs => 3 batches: 32, 32, 6
        List<String> inputs = new ArrayList<>();
        for (int i = 0; i < 70; i++) {
            inputs.add("chunk-" + i);
        }

        List<float[]> vectors = service.embedDocuments(inputs);

        ArgumentCaptor<EmbeddingRequest> captor = ArgumentCaptor.forClass(EmbeddingRequest.class);
        verify(model, times(3)).call(captor.capture());
        assertThat(captor.getAllValues().get(0).getInstructions()).hasSize(32);
        assertThat(captor.getAllValues().get(1).getInstructions()).hasSize(32);
        assertThat(captor.getAllValues().get(2).getInstructions()).hasSize(6);

        assertThat(vectors).hasSize(70);
        for (int i = 0; i < 70; i++) {
            assertThat(vectors.get(i)[0]).isEqualTo(markerFrom("doc: chunk-" + i));
        }
    }

    @Test
    void exactBatchBoundariesUseMinimalCalls() {
        EmbeddingService service = service("ollama", "", "", 32);
        when(model.call(any(EmbeddingRequest.class)))
                .thenAnswer(inv -> responseFor(((EmbeddingRequest) inv.getArgument(0)).getInstructions()));

        service.embedDocuments(Collections.nCopies(32, "a"));
        verify(model, times(1)).call(any(EmbeddingRequest.class));

        service.embedDocuments(Collections.nCopies(33, "b"));
        verify(model, times(3)).call(any(EmbeddingRequest.class));
    }

    @Test
    void rejectsNullOrBlankInputsBeforeCallingModel() {
        EmbeddingService service = service("ollama", "", "", 32);

        List<String> withNull = new ArrayList<>();
        withNull.add("valid");
        withNull.add(null);
        assertThatThrownBy(() -> service.embedDocuments(withNull)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.embedDocuments(List.of("valid", "   ")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.embedQuery("   ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.embedQuery(null)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(model);
    }

    @Test
    void rejectsNullResponseCardinalityMismatchAndInvalidIndices() {
        EmbeddingService service = service("ollama", "", "", 32);

        when(model.call(any(EmbeddingRequest.class))).thenReturn(null);
        assertThatThrownBy(() -> service.embedDocuments(List.of("one")))
                .isInstanceOf(EmbeddingDimensionMismatchException.class)
                .hasMessageContaining("null response");

        when(model.call(any(EmbeddingRequest.class)))
                .thenReturn(new EmbeddingResponse(List.of(new Embedding(vector(DIMENSIONS, 0.2f), 0))));
        assertThatThrownBy(() -> service.embedDocuments(List.of("one", "two")))
                .isInstanceOf(EmbeddingDimensionMismatchException.class)
                .hasMessageContaining("returned 1 vector(s) for 2 input(s)");

        when(model.call(any(EmbeddingRequest.class)))
                .thenReturn(new EmbeddingResponse(List.of(
                        new Embedding(vector(DIMENSIONS, 0.2f), 0),
                        new Embedding(vector(DIMENSIONS, 0.3f), 0))));
        assertThatThrownBy(() -> service.embedDocuments(List.of("one", "two")))
                .isInstanceOf(EmbeddingDimensionMismatchException.class)
                .hasMessageContaining("duplicate embedding index 0");

        when(model.call(any(EmbeddingRequest.class)))
                .thenReturn(new EmbeddingResponse(List.of(new Embedding(vector(DIMENSIONS, 0.2f), 5))));
        assertThatThrownBy(() -> service.embedDocuments(List.of("one")))
                .isInstanceOf(EmbeddingDimensionMismatchException.class)
                .hasMessageContaining("out-of-range index 5");
    }

    @Test
    void rejectsWrongDimensionsWithoutTruncationOrPadding() {
        EmbeddingService service = service("ollama", "", "", 32);

        when(model.call(any(EmbeddingRequest.class)))
                .thenReturn(new EmbeddingResponse(List.of(new Embedding(vector(512, 0.2f), 0))));
        assertThatThrownBy(() -> service.embedDocuments(List.of("short")))
                .isInstanceOf(EmbeddingDimensionMismatchException.class)
                .hasMessageContaining("512 dimensions, but 768 are expected");

        when(model.call(any(EmbeddingRequest.class)))
                .thenReturn(new EmbeddingResponse(List.of(new Embedding(vector(769, 0.2f), 0))));
        assertThatThrownBy(() -> service.embedQuery("long"))
                .isInstanceOf(EmbeddingDimensionMismatchException.class)
                .hasMessageContaining("769 dimensions, but 768 are expected");

        assertThat(sleeps).isEmpty();
    }

    @Test
    void rejectsNaNInfinityAndAllZeroVectors() {
        EmbeddingService service = service("ollama", "", "", 32);

        float[] withNaN = vector(DIMENSIONS, 0.1f);
        withNaN[7] = Float.NaN;
        when(model.call(any(EmbeddingRequest.class)))
                .thenReturn(new EmbeddingResponse(List.of(new Embedding(withNaN, 0))));
        assertThatThrownBy(() -> service.embedQuery("nan"))
                .isInstanceOf(EmbeddingDimensionMismatchException.class)
                .hasMessageContaining("non-finite");

        float[] withPosInf = vector(DIMENSIONS, 0.1f);
        withPosInf[2] = Float.POSITIVE_INFINITY;
        when(model.call(any(EmbeddingRequest.class)))
                .thenReturn(new EmbeddingResponse(List.of(new Embedding(withPosInf, 0))));
        assertThatThrownBy(() -> service.embedQuery("posinf"))
                .isInstanceOf(EmbeddingDimensionMismatchException.class)
                .hasMessageContaining("non-finite");

        float[] withNegInf = vector(DIMENSIONS, 0.1f);
        withNegInf[4] = Float.NEGATIVE_INFINITY;
        when(model.call(any(EmbeddingRequest.class)))
                .thenReturn(new EmbeddingResponse(List.of(new Embedding(withNegInf, 0))));
        assertThatThrownBy(() -> service.embedQuery("neginf"))
                .isInstanceOf(EmbeddingDimensionMismatchException.class)
                .hasMessageContaining("non-finite");

        float[] zeros = new float[DIMENSIONS];
        zeros[10] = -0.0f;
        when(model.call(any(EmbeddingRequest.class)))
                .thenReturn(new EmbeddingResponse(List.of(new Embedding(zeros, 0))));
        assertThatThrownBy(() -> service.embedQuery("zero"))
                .isInstanceOf(EmbeddingDimensionMismatchException.class)
                .hasMessageContaining("all zeros");
    }

    @Test
    void ollamaRetriesTransientErrorsWithExponentialBackoffAndStopsAfterThreeAttempts() {
        EmbeddingService service = service("ollama", "", "", 32);
        when(model.call(any(EmbeddingRequest.class)))
                .thenThrow(new TransientAiException("HTTP 503"))
                .thenThrow(new ResourceAccessException("timed out"))
                .thenReturn(new EmbeddingResponse(List.of(new Embedding(vector(DIMENSIONS, 0.5f), 0))));

        float[] result = service.embedQuery("retry-me");

        assertThat(result).hasSize(DIMENSIONS);
        verify(model, times(3)).call(any(EmbeddingRequest.class));
        assertThat(sleeps).containsExactly(Duration.ofSeconds(2), Duration.ofSeconds(4));
    }

    @Test
    void ollamaDoesNotRetryNonTransientErrors() {
        EmbeddingService service = service("ollama", "", "", 32);
        when(model.call(any(EmbeddingRequest.class)))
                .thenThrow(new NonTransientAiException("HTTP 400 - bad request"));

        assertThatThrownBy(() -> service.embedQuery("bad"))
                .isInstanceOf(NonTransientAiException.class);
        verify(model, times(1)).call(any(EmbeddingRequest.class));
        assertThat(sleeps).isEmpty();
    }

    @Test
    void ollamaPropagatesTransientFailureAfterExhaustingRetries() {
        EmbeddingService service = service("ollama", "", "", 32);
        when(model.call(any(EmbeddingRequest.class)))
                .thenThrow(new TransientAiException("HTTP 502 - bad gateway"));

        assertThatThrownBy(() -> service.embedQuery("down"))
                .isInstanceOf(TransientAiException.class)
                .hasMessageContaining("502");
        verify(model, times(3)).call(any(EmbeddingRequest.class));
        assertThat(sleeps).containsExactly(Duration.ofSeconds(2), Duration.ofSeconds(4));
    }

    @Test
    void openaiAndGoogleGenAiDoNotDoubleRetryInService() {
        EmbeddingService openAi = service("openai", "", "", 32);
        when(model.call(any(EmbeddingRequest.class)))
                .thenThrow(new TransientAiException("HTTP 429"));
        assertThatThrownBy(() -> openAi.embedQuery("q"))
                .isInstanceOf(TransientAiException.class);
        verify(model, times(1)).call(any(EmbeddingRequest.class));
        assertThat(sleeps).isEmpty();

        EmbeddingService gemini = service("google-genai", "", "", 32);
        when(model.call(any(EmbeddingRequest.class)))
                .thenThrow(new ResourceAccessException("socket reset"));
        assertThatThrownBy(() -> gemini.embedQuery("q"))
                .isInstanceOf(ResourceAccessException.class);
        verify(model, times(2)).call(any(EmbeddingRequest.class));
        assertThat(sleeps).isEmpty();
    }

    @Test
    void retryPolicyClassifiesHttpStatusCodesAndGoogleGenAiExceptions() {
        EmbeddingRetryPolicy policy = new EmbeddingRetryPolicy(
                2, Duration.ofSeconds(2), 2.0, Duration.ofSeconds(10), sleeps::add);

        assertThat(policy.shouldRetryInService("ollama",
                new HttpServerErrorException(HttpStatus.BAD_GATEWAY))).isTrue();
        assertThat(policy.shouldRetryInService("ollama",
                new HttpClientErrorException(HttpStatus.TOO_MANY_REQUESTS))).isTrue();
        assertThat(policy.shouldRetryInService("ollama",
                new HttpClientErrorException(HttpStatus.REQUEST_TIMEOUT))).isTrue();
        assertThat(policy.shouldRetryInService("ollama",
                new HttpClientErrorException(HttpStatus.UNAUTHORIZED))).isFalse();
        assertThat(policy.shouldRetryInService("ollama",
                new EmbeddingDimensionMismatchException("wrong dim"))).isFalse();
        assertThat(policy.shouldRetryInService("ollama",
                new RuntimeException(new TransientAiException("wrapped")))).isTrue();
        assertThat(policy.shouldRetryInService("ollama",
                new RuntimeException(new NonTransientAiException("wrapped")))).isFalse();

        assertThat(EmbeddingRetryPolicy.isGoogleGenAiTransientError(
                EmbeddingRetryPolicy.GOOGLE_GENAI_SERVER_EXCEPTION, null)).isTrue();
        assertThat(EmbeddingRetryPolicy.isGoogleGenAiTransientError(
                EmbeddingRetryPolicy.GOOGLE_GENAI_IO_EXCEPTION, null)).isTrue();
        assertThat(EmbeddingRetryPolicy.isGoogleGenAiTransientError(
                EmbeddingRetryPolicy.GOOGLE_GENAI_API_EXCEPTION, 429)).isTrue();
        assertThat(EmbeddingRetryPolicy.isGoogleGenAiTransientError(
                EmbeddingRetryPolicy.GOOGLE_GENAI_API_EXCEPTION, 408)).isTrue();
        assertThat(EmbeddingRetryPolicy.isGoogleGenAiTransientError(
                EmbeddingRetryPolicy.GOOGLE_GENAI_API_EXCEPTION, 503)).isTrue();
        assertThat(EmbeddingRetryPolicy.isGoogleGenAiTransientError(
                EmbeddingRetryPolicy.GOOGLE_GENAI_CLIENT_EXCEPTION, 400)).isFalse();
        assertThat(EmbeddingRetryPolicy.isGoogleGenAiTransientError(
                EmbeddingRetryPolicy.GOOGLE_GENAI_CLIENT_EXCEPTION, 401)).isFalse();
        assertThat(EmbeddingRetryPolicy.isGoogleGenAiTransientError(
                EmbeddingRetryPolicy.GOOGLE_GENAI_CLIENT_EXCEPTION, 403)).isFalse();
        assertThat(EmbeddingRetryPolicy.isGoogleGenAiTransientError(
                EmbeddingRetryPolicy.GOOGLE_GENAI_CLIENT_EXCEPTION, 404)).isFalse();
    }

    private EmbeddingService service(String provider, String docPrefix, String queryPrefix, int batchSize) {
        EmbeddingProfile profile = new EmbeddingProfile(1L, provider, "test-model", "sha256:abc",
                DIMENSIONS, docPrefix, EmbeddingProfile.DOCUMENT_PREPROCESSING_VERSION,
                queryPrefix, EmbeddingProfile.QUERY_PREPROCESSING_VERSION);
        EmbeddingProperties props = new EmbeddingProperties("test-model", DIMENSIONS, docPrefix, queryPrefix,
                batchSize, new EmbeddingProperties.Probe(3, Duration.ofMillis(10)));
        EmbeddingRetryPolicy policy = new EmbeddingRetryPolicy(
                2, Duration.ofSeconds(2), 2.0, Duration.ofSeconds(10), sleeps::add);
        return new EmbeddingService(model, new ActiveEmbeddingProfile(profile), props, policy);
    }

    private static EmbeddingResponse responseFor(List<String> instructions) {
        List<Embedding> embeddings = new ArrayList<>(instructions.size());
        for (int i = 0; i < instructions.size(); i++) {
            embeddings.add(new Embedding(vectorWithMarker(DIMENSIONS, markerFrom(instructions.get(i))), i));
        }
        return new EmbeddingResponse(embeddings);
    }

    private static float markerFrom(String text) {
        int hash = 1;
        for (byte b : text.getBytes(StandardCharsets.UTF_8)) {
            hash = 31 * hash + b;
        }
        return ((hash & 0x7FFF) + 1) / 1000.0f;
    }

    private static float[] vector(int size, float fill) {
        float[] v = new float[size];
        Arrays.fill(v, fill);
        return v;
    }

    private static float[] vectorWithMarker(int size, float marker) {
        float[] v = vector(size, 0.01f);
        v[0] = marker;
        return v;
    }
}
