package com.documind.rag;

import com.documind.rag.CitationValidationResult.AbstentionReason;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;

/**
 * Orchestrates the grounded RAG question-answering pipeline (docs/rag-implementation.md §4.1–§4.5):
 * {@code embedQuery → vectorSearch → threshold/top-K gate → PromptBuilder → single ChatModel call →
 * canary check → CitationValidator}.
 *
 * <p>Never adds an outer retry loop around {@link ChatModel#call}: provider-specific retry policies from
 * {@link ChatConfiguration} (Ollama) and {@code application-chat-{openai,groq}.yml} (OpenAI/Groq SDK) own retries.
 */
@Service
public class RagService {

    static final String METRIC_EMBEDDING_DURATION = "documind.rag.embedding.duration";
    static final String METRIC_SEARCH_DURATION = "documind.rag.search.duration";
    static final String METRIC_LLM_DURATION = "documind.rag.llm.duration";
    static final String METRIC_ABSTENTIONS_RETRIEVAL = "documind.rag.abstentions.retrieval";
    static final String METRIC_ABSTENTIONS_UNCITED = "documind.rag.abstentions.uncited";
    static final String METRIC_ABSTENTIONS_SENTINEL = "documind.rag.abstentions.sentinel";
    static final String METRIC_LLM_CALLS_AVOIDED = "documind.rag.llm.calls_avoided";
    static final String METRIC_INVALID_CITATIONS = "documind.rag.citations.invalid";
    static final String METRIC_PROMPT_LEAK_DETECTED = "documind.rag.prompt_leak.detected";

    private static final Logger log = LoggerFactory.getLogger(RagService.class);

    private final EmbeddingService embeddingService;
    private final ActiveEmbeddingProfile activeProfile;
    private final VectorSearchRepository vectorSearchRepository;
    private final PromptBuilder promptBuilder;
    private final ChatModel chatModel;
    private final CitationValidator citationValidator;
    private final RagProperties ragProperties;
    private final AiProperties aiProperties;
    private final MeterRegistry meterRegistry;

    public RagService(EmbeddingService embeddingService,
            ActiveEmbeddingProfile activeProfile,
            VectorSearchRepository vectorSearchRepository,
            PromptBuilder promptBuilder,
            ChatModel chatModel,
            CitationValidator citationValidator,
            RagProperties ragProperties,
            AiProperties aiProperties,
            MeterRegistry meterRegistry) {
        this.embeddingService = Objects.requireNonNull(embeddingService, "embeddingService must not be null");
        this.activeProfile = Objects.requireNonNull(activeProfile, "activeProfile must not be null");
        this.vectorSearchRepository = Objects.requireNonNull(
                vectorSearchRepository, "vectorSearchRepository must not be null");
        this.promptBuilder = Objects.requireNonNull(promptBuilder, "promptBuilder must not be null");
        this.chatModel = Objects.requireNonNull(chatModel, "chatModel must not be null");
        this.citationValidator = Objects.requireNonNull(citationValidator, "citationValidator must not be null");
        this.ragProperties = Objects.requireNonNull(ragProperties, "ragProperties must not be null");
        this.aiProperties = Objects.requireNonNull(aiProperties, "aiProperties must not be null");
        this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry must not be null");
    }

    /**
     * Answers {@code question} grounded strictly in {@code userId}'s compatible {@code COMPLETED} document chunks
     * (optionally scoped to {@code scopeDocumentId}).
     */
    public RagAnswer answer(UUID userId, UUID scopeDocumentId, String question, List<ChatTurn> history) {
        return executeWithTrace(userId, scopeDocumentId, question, history).answer();
    }

    /**
     * Executes the full RAG pipeline and returns both the final {@link RagAnswer} and stage-level trace metadata
     * (retrieved/qualifying chunk lists, canary-leak flag, and embed/search/LLM/total millisecond latencies).
     */
    public RagExecutionTrace executeWithTrace(
            UUID userId, UUID scopeDocumentId, String question, List<ChatTurn> history) {
        Objects.requireNonNull(userId, "userId must not be null");
        if (question == null || question.isBlank()) {
            throw new IllegalArgumentException("question must not be null or blank");
        }

        long totalStart = System.nanoTime();

        // 1. Query embedding
        long embedStart = System.nanoTime();
        float[] queryVector = embedQuestion(question);
        long embedLatencyMs = elapsedMillis(embedStart);

        // 2. Ownership-scoped, embedding-profile-filtered vector search
        long searchStart = System.nanoTime();
        List<RetrievedChunk> retrieved = searchChunks(userId, scopeDocumentId, queryVector);
        long searchLatencyMs = elapsedMillis(searchStart);

        // 3. Similarity threshold + top-K enforcement and retrieval gate
        double threshold = ragProperties.similarityThreshold();
        int topK = ragProperties.topK();
        List<RetrievedChunk> qualifying = retrieved.stream()
                .filter(chunk -> chunk.similarity() >= threshold)
                .limit(topK)
                .toList();

        if (qualifying.isEmpty()) {
            meterRegistry.counter(METRIC_ABSTENTIONS_RETRIEVAL).increment();
            meterRegistry.counter(METRIC_LLM_CALLS_AVOIDED).increment();
            RagAnswer abstention = new RagAnswer(
                    CitationValidator.ABSTENTION_INSUFFICIENT_CONTEXT,
                    false,
                    List.of(),
                    false,
                    retrieved.size(),
                    0,
                    0);
            return new RagExecutionTrace(
                    abstention, retrieved, qualifying, false,
                    embedLatencyMs, searchLatencyMs, 0L, elapsedMillis(totalStart));
        }

        // 4. Context budgeting + prompt assembly
        PromptBuilder.BuiltPrompt built = promptBuilder.build(qualifying, history, question);

        // 5. Single ChatModel call (no outer retry loop)
        long llmStart = System.nanoTime();
        String rawResponse = callChatModel(built);
        long llmLatencyMs = elapsedMillis(llmStart);

        // 6. Canary leak defense-in-depth (never log raw response or canary token)
        if (rawResponse != null && rawResponse.contains(ragProperties.canaryToken())) {
            log.warn("Suppressed model response containing internal prompt canary");
            meterRegistry.counter(METRIC_PROMPT_LEAK_DETECTED).increment();
            RagAnswer suppressed = new RagAnswer(
                    CitationValidator.ABSTENTION_INSUFFICIENT_CONTEXT,
                    false,
                    List.of(),
                    true,
                    retrieved.size(),
                    qualifying.size(),
                    0);
            return new RagExecutionTrace(
                    suppressed, retrieved, qualifying, true,
                    embedLatencyMs, searchLatencyMs, llmLatencyMs, elapsedMillis(totalStart));
        }

        // 7. Citation validation against the exact chunks actually included inside <context>
        CitationValidationResult validated = citationValidator.validate(rawResponse, built.includedChunks());
        if (validated.invalidCitationCount() > 0) {
            meterRegistry.counter(METRIC_INVALID_CITATIONS).increment(validated.invalidCitationCount());
        }
        if (!validated.answerFound()) {
            if (validated.abstentionReason() == AbstentionReason.UNCITED_ANSWER) {
                meterRegistry.counter(METRIC_ABSTENTIONS_UNCITED).increment();
            } else if (validated.abstentionReason() == AbstentionReason.INSUFFICIENT_CONTEXT_SENTINEL) {
                meterRegistry.counter(METRIC_ABSTENTIONS_SENTINEL).increment();
            }
        }

        RagAnswer answer = new RagAnswer(
                validated.content(),
                validated.answerFound(),
                validated.sources(),
                true,
                retrieved.size(),
                qualifying.size(),
                validated.invalidCitationCount());
        return new RagExecutionTrace(
                answer, retrieved, qualifying, false,
                embedLatencyMs, searchLatencyMs, llmLatencyMs, elapsedMillis(totalStart));
    }

    private static long elapsedMillis(long startNanos) {
        return Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
    }

    private float[] embedQuestion(String question) {
        String provider = normalizeProvider(aiProperties.embeddingProvider());
        Timer.Sample sample = Timer.start(meterRegistry);
        String outcome = "success";
        try {
            return embeddingService.embedQuery(question);
        } catch (RuntimeException ex) {
            RuntimeException translated = translateProviderException("embedding", provider, ex);
            outcome = translated instanceof AiProviderTimeoutException ? "timeout" : "error";
            throw translated;
        } finally {
            sample.stop(meterRegistry.timer(METRIC_EMBEDDING_DURATION, "provider", provider, "outcome", outcome));
        }
    }

    private List<RetrievedChunk> searchChunks(UUID userId, UUID scopeDocumentId, float[] queryVector) {
        String scopeTag = scopeDocumentId == null ? "all" : "document";
        Timer.Sample sample = Timer.start(meterRegistry);
        try {
            return vectorSearchRepository.search(
                    userId, activeProfile.id(), scopeDocumentId, queryVector, ragProperties.topK());
        } catch (EmbeddingDimensionMismatchException ex) {
            log.warn("Vector search rejected query embedding due to dimension mismatch");
            throw new AiProviderUnavailableException(ex);
        } finally {
            sample.stop(meterRegistry.timer(METRIC_SEARCH_DURATION, "scope", scopeTag));
        }
    }

    private String callChatModel(PromptBuilder.BuiltPrompt built) {
        String provider = normalizeProvider(aiProperties.chatProvider());
        Timer.Sample sample = Timer.start(meterRegistry);
        String outcome = "success";
        try {
            ChatResponse response = chatModel.call(built.prompt());
            if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
                outcome = "error";
                log.warn("Chat provider '{}' returned an empty response envelope", provider);
                throw new AiProviderUnavailableException();
            }
            return response.getResult().getOutput().getText();
        } catch (AiProviderUnavailableException ex) {
            outcome = "error";
            throw ex;
        } catch (RuntimeException ex) {
            RuntimeException translated = translateProviderException("chat", provider, ex);
            outcome = translated instanceof AiProviderTimeoutException ? "timeout" : "error";
            throw translated;
        } finally {
            sample.stop(meterRegistry.timer(METRIC_LLM_DURATION, "provider", provider, "outcome", outcome));
        }
    }

    private RuntimeException translateProviderException(String stage, String provider, RuntimeException ex) {
        if (containsInterrupted(ex)) {
            Thread.currentThread().interrupt();
        }
        boolean timeout = isTimeout(ex);
        // Never log raw exception message/headers/body to avoid leaking keys or request payloads.
        log.warn("AI {} call to provider '{}' failed ({}): {}",
                stage, provider, timeout ? "timeout" : "unavailable", ex.getClass().getSimpleName());
        return timeout ? new AiProviderTimeoutException(ex) : new AiProviderUnavailableException(ex);
    }

    private static boolean containsInterrupted(Throwable throwable) {
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable current = throwable; current != null && visited.add(current); current = current.getCause()) {
            if (current instanceof InterruptedException) {
                return true;
            }
        }
        return false;
    }

    private static boolean isTimeout(Throwable throwable) {
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable current = throwable; current != null && visited.add(current); current = current.getCause()) {
            if (current instanceof SocketTimeoutException
                    || current instanceof HttpTimeoutException
                    || current instanceof TimeoutException
                    || current instanceof InterruptedIOException) {
                return true;
            }
            if (current instanceof HttpStatusCodeException httpEx) {
                int code = httpEx.getStatusCode().value();
                if (code == 408 || code == 504) {
                    return true;
                }
            }
            String className = current.getClass().getName();
            if ("com.openai.errors.OpenAIIoException".equals(className)
                    || "com.google.genai.errors.GenAiIOException".equals(className)) {
                String message = current.getMessage();
                if (message != null) {
                    String lower = message.toLowerCase(Locale.ROOT);
                    if (lower.contains("timeout") || lower.contains("timed out")) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static String normalizeProvider(String provider) {
        if (provider == null || provider.isBlank()) {
            return "unknown";
        }
        return provider.trim().toLowerCase(Locale.ROOT);
    }
}
