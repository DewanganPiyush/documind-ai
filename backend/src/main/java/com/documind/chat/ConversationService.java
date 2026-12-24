package com.documind.chat;

import com.documind.chat.dto.AskQuestionResponse;
import com.documind.chat.dto.ChatMessageResponse;
import com.documind.chat.dto.ConversationResponse;
import com.documind.chat.dto.CreateConversationRequest;
import com.documind.common.exception.InvalidField;
import com.documind.common.exception.ValidationFailedException;
import com.documind.common.web.PageResponse;
import com.documind.document.Document;
import com.documind.document.DocumentNameView;
import com.documind.document.DocumentNotFoundException;
import com.documind.document.DocumentNotReadyException;
import com.documind.document.DocumentReindexRequiredException;
import com.documind.document.DocumentRepository;
import com.documind.document.DocumentStatus;
import com.documind.rag.ActiveEmbeddingProfile;
import com.documind.rag.AiProperties;
import com.documind.rag.ChatTurn;
import com.documind.rag.RagAnswer;
import com.documind.rag.RagProperties;
import com.documind.rag.RagService;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Ownership-scoped conversation management and three-step non-transactional RAG question handling.
 *
 * <p>{@link #askQuestion} is intentionally <b>not</b> annotated with {@code @Transactional}:
 * <ol>
 *   <li>Short read-only transaction: verify ownership, document readiness, and active embedding profile; load recent
 *       history and capture {@code expectedUpdatedAt}.</li>
 *   <li>Non-transactional execution: invoke {@link RagService#answer} with no open DB transaction or connection.</li>
 *   <li>Short atomic write transaction: execute conditional optimistic-concurrency {@code updated_at} update first
 *       (returning {@code 404} if deleted or {@code 409 CONVERSATION_CONFLICT} if modified concurrently), compute
 *       strict microsecond-ordered timestamps, and persist both messages atomically.</li>
 * </ol>
 */
@Service
public class ConversationService {

    public static final String DEFAULT_TITLE = "New Conversation";
    static final int AUTO_TITLE_MAX_LENGTH = 60;
    static final int DEFAULT_PAGE = 0;
    static final int DEFAULT_CONVERSATIONS_SIZE = 20;
    static final int DEFAULT_MESSAGES_SIZE = 50;
    static final int MAX_SIZE = 100;
    static final int MIN_QUESTION_LENGTH = 3;
    static final int MAX_QUESTION_LENGTH = 1000;

    private static final Pattern WHITESPACE_RUN = Pattern.compile("\\s+");
    private static final Sort CONVERSATION_LIST_SORT = Sort.by(
            Sort.Order.desc("updatedAt"), Sort.Order.asc("id"));

    private final ConversationRepository conversations;
    private final ChatMessageRepository messages;
    private final DocumentRepository documents;
    private final ActiveEmbeddingProfile activeProfile;
    private final RagService ragService;
    private final RagProperties ragProperties;
    private final AiProperties aiProperties;
    private final Environment environment;
    private final TransactionTemplate readTx;
    private final TransactionTemplate writeTx;
    private final Clock clock;

    @Autowired
    public ConversationService(
            ConversationRepository conversations,
            ChatMessageRepository messages,
            DocumentRepository documents,
            ActiveEmbeddingProfile activeProfile,
            RagService ragService,
            RagProperties ragProperties,
            AiProperties aiProperties,
            Environment environment,
            PlatformTransactionManager transactionManager) {
        this(conversations, messages, documents, activeProfile, ragService, ragProperties, aiProperties,
                environment, transactionManager, Clock.systemUTC());
    }

    ConversationService(
            ConversationRepository conversations,
            ChatMessageRepository messages,
            DocumentRepository documents,
            ActiveEmbeddingProfile activeProfile,
            RagService ragService,
            RagProperties ragProperties,
            AiProperties aiProperties,
            Environment environment,
            PlatformTransactionManager transactionManager,
            Clock clock) {
        this.conversations = Objects.requireNonNull(conversations, "conversations must not be null");
        this.messages = Objects.requireNonNull(messages, "messages must not be null");
        this.documents = Objects.requireNonNull(documents, "documents must not be null");
        this.activeProfile = Objects.requireNonNull(activeProfile, "activeProfile must not be null");
        this.ragService = Objects.requireNonNull(ragService, "ragService must not be null");
        this.ragProperties = Objects.requireNonNull(ragProperties, "ragProperties must not be null");
        this.aiProperties = Objects.requireNonNull(aiProperties, "aiProperties must not be null");
        this.environment = Objects.requireNonNull(environment, "environment must not be null");
        Objects.requireNonNull(transactionManager, "transactionManager must not be null");
        this.readTx = new TransactionTemplate(transactionManager);
        this.readTx.setReadOnly(true);
        this.writeTx = new TransactionTemplate(transactionManager);
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    public ConversationResponse create(UUID userId, CreateConversationRequest request) {
        Objects.requireNonNull(userId, "userId must not be null");
        String rawTitle = request == null ? null : request.title();
        UUID documentId = request == null ? null : request.documentId();

        String title = (rawTitle == null || rawTitle.isBlank()) ? DEFAULT_TITLE : rawTitle.trim();
        if (title.length() > Conversation.MAX_TITLE_LENGTH) {
            throw new ValidationFailedException(
                    "title", "title must not exceed " + Conversation.MAX_TITLE_LENGTH + " characters");
        }

        return writeTx.execute(status -> {
            String documentName = null;
            if (documentId != null) {
                Document doc = loadAndVerifyScopedDocument(documentId, userId);
                documentName = doc.getOriginalFilename();
            }
            Conversation saved = conversations.saveAndFlush(
                    Conversation.create(userId, documentId, title, clock.instant()));
            return ConversationResponse.from(saved, documentName);
        });
    }

    public PageResponse<ConversationResponse> list(UUID userId, String rawPage, String rawSize) {
        Objects.requireNonNull(userId, "userId must not be null");
        PageParams params = parsePageParams(rawPage, rawSize, DEFAULT_CONVERSATIONS_SIZE);

        return readTx.execute(status -> {
            Page<Conversation> page = conversations.findByUserId(
                    userId, PageRequest.of(params.page(), params.size(), CONVERSATION_LIST_SORT));
            List<UUID> documentIds = page.getContent().stream()
                    .map(Conversation::getDocumentId)
                    .filter(Objects::nonNull)
                    .distinct()
                    .toList();
            Map<UUID, String> documentNames = documentIds.isEmpty()
                    ? Map.of()
                    : documents.findNamesByUserIdAndIdIn(userId, documentIds).stream()
                            .collect(Collectors.toMap(DocumentNameView::id, DocumentNameView::originalFilename));
            Page<ConversationResponse> mapped = page.map(
                    conv -> ConversationResponse.from(conv, documentNames.get(conv.getDocumentId())));
            return PageResponse.from(mapped);
        });
    }

    public ConversationResponse getDetail(UUID userId, UUID conversationId) {
        Objects.requireNonNull(userId, "userId must not be null");
        Objects.requireNonNull(conversationId, "conversationId must not be null");

        return readTx.execute(status -> {
            Conversation conv = conversations.findByIdAndUserId(conversationId, userId)
                    .orElseThrow(ConversationNotFoundException::new);
            String documentName = conv.getDocumentId() == null
                    ? null
                    : documents.findByIdAndUserId(conv.getDocumentId(), userId)
                            .map(Document::getOriginalFilename)
                            .orElse(null);
            return ConversationResponse.from(conv, documentName);
        });
    }

    public PageResponse<ChatMessageResponse> getMessages(
            UUID userId, UUID conversationId, String rawPage, String rawSize) {
        Objects.requireNonNull(userId, "userId must not be null");
        Objects.requireNonNull(conversationId, "conversationId must not be null");
        PageParams params = parsePageParams(rawPage, rawSize, DEFAULT_MESSAGES_SIZE);

        return readTx.execute(status -> {
            conversations.findByIdAndUserId(conversationId, userId)
                    .orElseThrow(ConversationNotFoundException::new);
            Page<ChatMessage> page = messages.findByConversationIdOrderByCreatedAtAscIdAsc(
                    conversationId, PageRequest.of(params.page(), params.size()));
            return PageResponse.from(page.map(ChatMessageResponse::from));
        });
    }

    public AskQuestionResponse askQuestion(UUID userId, UUID conversationId, String rawQuestion) {
        Objects.requireNonNull(userId, "userId must not be null");
        Objects.requireNonNull(conversationId, "conversationId must not be null");
        String question = validateQuestion(rawQuestion);

        // Step 1: short read-only transaction to validate ownership/readiness and capture concurrency token + history.
        PreparedQuestion prepared = readTx.execute(status -> prepareQuestion(userId, conversationId));

        // Step 2: non-transactional RAG execution (no DB transaction or connection held during AI calls).
        long startNanos = System.nanoTime();
        RagAnswer ragAnswer = ragService.answer(userId, prepared.documentId(), question, prepared.history());
        int latencyMs = elapsedMillisBounded(startNanos);
        String modelUsed = ragAnswer.llmCalled() ? resolveChatModelName() : null;
        boolean shouldAutoTitle = prepared.firstMessage() && DEFAULT_TITLE.equals(prepared.currentTitle());
        String autoTitle = shouldAutoTitle ? buildAutoTitle(question) : null;

        // Step 3: short atomic write transaction guarded by optimistic updated_at concurrency check.
        return writeTx.execute(status -> {
            int updated = shouldAutoTitle
                    ? conversations.advanceUpdatedAtAndTitleIfUnchanged(
                            conversationId, userId, prepared.expectedUpdatedAt(), autoTitle)
                    : conversations.advanceUpdatedAtIfUnchanged(
                            conversationId, userId, prepared.expectedUpdatedAt());
            if (updated == 0) {
                if (conversations.findByIdAndUserId(conversationId, userId).isEmpty()) {
                    throw new ConversationNotFoundException();
                }
                throw new ConversationConflictException();
            }

            Instant latestExisting = messages.findFirstByConversationIdOrderByCreatedAtDescIdDesc(conversationId)
                    .map(ChatMessage::getCreatedAt)
                    .orElse(null);

            Instant nowMicros = clock.instant().truncatedTo(ChronoUnit.MICROS);
            Instant userCreatedAt = (latestExisting != null && !nowMicros.isAfter(latestExisting))
                    ? latestExisting.plus(1, ChronoUnit.MICROS)
                    : nowMicros;

            Instant afterUserMicros = clock.instant().truncatedTo(ChronoUnit.MICROS);
            Instant assistantCreatedAt = afterUserMicros.isAfter(userCreatedAt)
                    ? afterUserMicros
                    : userCreatedAt.plus(1, ChronoUnit.MICROS);

            ChatMessage savedUser = messages.saveAndFlush(
                    ChatMessage.userMessage(conversationId, question, userCreatedAt));
            ChatMessage savedAssistant = messages.saveAndFlush(ChatMessage.assistantMessage(
                    conversationId,
                    ragAnswer.content(),
                    ragAnswer.answerFound(),
                    ragAnswer.sources(),
                    modelUsed,
                    latencyMs,
                    assistantCreatedAt));

            return new AskQuestionResponse(
                    ChatMessageResponse.from(savedUser),
                    ChatMessageResponse.from(savedAssistant));
        });
    }

    public void delete(UUID userId, UUID conversationId) {
        Objects.requireNonNull(userId, "userId must not be null");
        Objects.requireNonNull(conversationId, "conversationId must not be null");

        writeTx.executeWithoutResult(status -> {
            int deleted = conversations.deleteByIdAndUserId(conversationId, userId);
            if (deleted == 0) {
                throw new ConversationNotFoundException();
            }
        });
    }

    private PreparedQuestion prepareQuestion(UUID userId, UUID conversationId) {
        Conversation conv = conversations.findByIdAndUserId(conversationId, userId)
                .orElseThrow(ConversationNotFoundException::new);
        if (conv.getDocumentId() != null) {
            loadAndVerifyScopedDocument(conv.getDocumentId(), userId);
        }

        int maxHistory = ragProperties.maxHistoryMessages();
        boolean firstMessage;
        List<ChatTurn> history;

        if (maxHistory <= 0) {
            firstMessage = messages.findFirstByConversationIdOrderByCreatedAtDescIdDesc(conversationId).isEmpty();
            history = List.of();
        } else {
            List<ChatMessage> recentDesc = maxHistory == 4
                    ? messages.findTop4ByConversationIdOrderByCreatedAtDescIdDesc(conversationId)
                    : messages.findByConversationIdOrderByCreatedAtDescIdDesc(
                            conversationId, PageRequest.of(0, maxHistory));
            firstMessage = recentDesc.isEmpty();
            List<ChatMessage> chronological = new ArrayList<>(recentDesc);
            Collections.reverse(chronological);
            history = chronological.stream()
                    .map(m -> new ChatTurn(
                            m.getRole() == MessageRole.USER ? ChatTurn.Role.USER : ChatTurn.Role.ASSISTANT,
                            m.getContent()))
                    .toList();
        }

        return new PreparedQuestion(
                conv.getDocumentId(), conv.getTitle(), conv.getUpdatedAt(), firstMessage, history);
    }

    private Document loadAndVerifyScopedDocument(UUID documentId, UUID userId) {
        Document doc = documents.findByIdAndUserId(documentId, userId)
                .orElseThrow(DocumentNotFoundException::new);
        if (doc.getStatus() != DocumentStatus.COMPLETED) {
            throw new DocumentNotReadyException();
        }
        if (!Objects.equals(doc.getEmbeddingProfileId(), activeProfile.id())) {
            throw new DocumentReindexRequiredException();
        }
        return doc;
    }

    private String resolveChatModelName() {
        String provider = aiProperties.chatProvider() == null
                ? ""
                : aiProperties.chatProvider().trim().toLowerCase(Locale.ROOT);
        String key = switch (provider) {
            case "ollama" -> "spring.ai.ollama.chat.options.model";
            case "openai", "groq" -> "spring.ai.openai.chat.options.model";
            case "google-genai" -> "spring.ai.google.genai.chat.options.model";
            default -> null;
        };
        if (key == null) {
            return null;
        }
        String value = environment.getProperty(key);
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.length() <= ChatMessage.MAX_MODEL_LENGTH
                ? trimmed
                : trimmed.substring(0, ChatMessage.MAX_MODEL_LENGTH);
    }

    private static String validateQuestion(String rawQuestion) {
        if (rawQuestion == null || rawQuestion.isBlank()) {
            throw new ValidationFailedException("question", "question must not be blank");
        }
        String trimmed = rawQuestion.trim();
        if (trimmed.length() < MIN_QUESTION_LENGTH || trimmed.length() > MAX_QUESTION_LENGTH) {
            throw new ValidationFailedException("question",
                    "question must be between " + MIN_QUESTION_LENGTH + " and " + MAX_QUESTION_LENGTH + " characters");
        }
        return trimmed;
    }

    static String buildAutoTitle(String question) {
        String collapsed = WHITESPACE_RUN.matcher(question).replaceAll(" ").trim();
        if (collapsed.length() <= AUTO_TITLE_MAX_LENGTH) {
            return collapsed;
        }
        return collapsed.substring(0, AUTO_TITLE_MAX_LENGTH).stripTrailing();
    }

    private static int elapsedMillisBounded(long startNanos) {
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
        if (elapsedMs < 0) {
            return 0;
        }
        return elapsedMs > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) elapsedMs;
    }

    static PageParams parsePageParams(String rawPage, String rawSize, int defaultSize) {
        List<InvalidField> errors = new ArrayList<>();
        int page = DEFAULT_PAGE;
        if (rawPage != null) {
            try {
                page = Integer.parseInt(rawPage);
                if (page < 0) {
                    errors.add(new InvalidField("page", "must be greater than or equal to 0"));
                }
            } catch (NumberFormatException ex) {
                errors.add(new InvalidField("page", "must be a valid integer"));
            }
        }

        int size = defaultSize;
        if (rawSize != null) {
            try {
                size = Integer.parseInt(rawSize);
                if (size < 1 || size > MAX_SIZE) {
                    errors.add(new InvalidField("size", "must be between 1 and " + MAX_SIZE));
                }
            } catch (NumberFormatException ex) {
                errors.add(new InvalidField("size", "must be a valid integer"));
            }
        }

        if (!errors.isEmpty()) {
            throw new ValidationFailedException(errors);
        }
        return new PageParams(page, size);
    }

    private record PreparedQuestion(
            UUID documentId,
            String currentTitle,
            Instant expectedUpdatedAt,
            boolean firstMessage,
            List<ChatTurn> history) {
    }

    record PageParams(int page, int size) {
    }
}
