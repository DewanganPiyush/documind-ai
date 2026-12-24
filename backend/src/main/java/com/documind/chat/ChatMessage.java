package com.documind.chat;

import com.documind.rag.CitationSource;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * Append-only chat message mapped to the 9-column {@code chat_messages} table in {@code V1__init_schema.sql}.
 *
 * <p>There is intentionally no {@code updatedAt}, no {@code @CreationTimestamp}, and no mutator methods: callers
 * supply explicit {@code createdAt} instants (truncated to microsecond precision to match PostgreSQL
 * {@code TIMESTAMPTZ}) so message ordering remains deterministic.
 */
@Entity
@Table(name = "chat_messages")
public class ChatMessage {

    public static final int MAX_MODEL_LENGTH = 100;

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "conversation_id", nullable = false, updatable = false)
    private UUID conversationId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 20)
    private MessageRole role;

    @Column(nullable = false, updatable = false, columnDefinition = "TEXT")
    private String content;

    @Column(name = "answer_found", updatable = false)
    private Boolean answerFound;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "sources", updatable = false, columnDefinition = "jsonb")
    private List<CitationSource> sources;

    @Column(name = "model", updatable = false, length = MAX_MODEL_LENGTH)
    private String model;

    @Column(name = "latency_ms", updatable = false)
    private Integer latencyMs;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    /** Required by JPA. */
    protected ChatMessage() {
    }

    private ChatMessage(UUID conversationId, MessageRole role, String content, Boolean answerFound,
            List<CitationSource> sources, String model, Integer latencyMs, Instant createdAt) {
        this.conversationId = Objects.requireNonNull(conversationId, "conversationId must not be null");
        this.role = Objects.requireNonNull(role, "role must not be null");
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("content must not be null or blank");
        }
        this.content = content;
        this.answerFound = answerFound;
        this.sources = sources == null ? null : List.copyOf(sources);
        if (model != null && model.length() > MAX_MODEL_LENGTH) {
            throw new IllegalArgumentException("model must not exceed " + MAX_MODEL_LENGTH + " characters");
        }
        this.model = model;
        if (latencyMs != null && latencyMs < 0) {
            throw new IllegalArgumentException("latencyMs must be >= 0");
        }
        this.latencyMs = latencyMs;
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt must not be null")
                .truncatedTo(ChronoUnit.MICROS);
    }

    /** Creates an append-only {@link MessageRole#USER} message with an explicit caller-supplied timestamp. */
    public static ChatMessage userMessage(UUID conversationId, String content, Instant createdAt) {
        return new ChatMessage(conversationId, MessageRole.USER, content, null, null, null, null, createdAt);
    }

    /** Creates an append-only {@link MessageRole#ASSISTANT} message with an immutable citation snapshot. */
    public static ChatMessage assistantMessage(UUID conversationId, String content, boolean answerFound,
            List<CitationSource> sources, String model, Integer latencyMs, Instant createdAt) {
        Objects.requireNonNull(sources, "sources must not be null");
        return new ChatMessage(conversationId, MessageRole.ASSISTANT, content, answerFound,
                List.copyOf(sources), model, latencyMs, createdAt);
    }

    public UUID getId() {
        return id;
    }

    public UUID getConversationId() {
        return conversationId;
    }

    public MessageRole getRole() {
        return role;
    }

    public String getContent() {
        return content;
    }

    public Boolean getAnswerFound() {
        return answerFound;
    }

    /** Returns an immutable copy of the citation snapshot, or {@code null} for user messages. */
    public List<CitationSource> getSources() {
        return sources == null ? null : List.copyOf(sources);
    }

    public String getModel() {
        return model;
    }

    public Integer getLatencyMs() {
        return latencyMs;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    @Override
    public String toString() {
        return "ChatMessage[id=" + id + ", conversationId=" + conversationId + ", role=" + role
                + ", answerFound=" + answerFound + ", createdAt=" + createdAt + "]";
    }
}
