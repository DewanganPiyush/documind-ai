package com.documind.chat;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;

/**
 * Chat conversation mapped to the 6-column {@code conversations} table in {@code V1__init_schema.sql}.
 *
 * <p>Design choices:
 * <ul>
 *   <li>Scalar foreign keys ({@code userId}, nullable {@code documentId}) match {@code open-in-view: false} and
 *       rely on PostgreSQL's composite foreign key {@code fk_conversations_document_owner} and
 *       {@code ON DELETE CASCADE} rather than JPA associations.</li>
 *   <li>{@code createdAt} and {@code updatedAt} are truncated to microsecond precision (matching PostgreSQL
 *       {@code TIMESTAMPTZ}) so in-memory values match database round-trips for optimistic concurrency checks.</li>
 *   <li>No public setters; mutations go through {@link #rename(String)} and {@link #touch(Instant)}.</li>
 * </ul>
 */
@Entity
@Table(name = "conversations")
public class Conversation {

    public static final int MAX_TITLE_LENGTH = 200;

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "document_id", updatable = false)
    private UUID documentId;

    @Column(nullable = false, length = MAX_TITLE_LENGTH)
    private String title;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /** Required by JPA. */
    protected Conversation() {
    }

    private Conversation(UUID userId, UUID documentId, String title, Instant createdAt) {
        this.userId = Objects.requireNonNull(userId, "userId must not be null");
        this.documentId = documentId;
        this.title = validateTitle(title);
        Instant truncated = Objects.requireNonNull(createdAt, "createdAt must not be null")
                .truncatedTo(ChronoUnit.MICROS);
        this.createdAt = truncated;
        this.updatedAt = truncated;
    }

    /** Creates a new conversation stamped with the current UTC instant truncated to microseconds. */
    public static Conversation create(UUID userId, UUID documentId, String title) {
        return create(userId, documentId, title, Instant.now());
    }

    /** Creates a new conversation with an explicit {@code createdAt} truncated to PostgreSQL microsecond precision. */
    public static Conversation create(UUID userId, UUID documentId, String title, Instant createdAt) {
        return new Conversation(userId, documentId, title, createdAt);
    }

    /** Updates the conversation title after validating length and non-blank content. */
    public void rename(String newTitle) {
        this.title = validateTitle(newTitle);
    }

    /** Advances {@code updatedAt} using microsecond precision matching PostgreSQL {@code TIMESTAMPTZ}. */
    public void touch(Instant newUpdatedAt) {
        this.updatedAt = Objects.requireNonNull(newUpdatedAt, "newUpdatedAt must not be null")
                .truncatedTo(ChronoUnit.MICROS);
    }

    private static String validateTitle(String rawTitle) {
        if (rawTitle == null || rawTitle.isBlank()) {
            throw new IllegalArgumentException("title must not be null or blank");
        }
        String trimmed = rawTitle.trim();
        if (trimmed.length() > MAX_TITLE_LENGTH) {
            throw new IllegalArgumentException("title must not exceed " + MAX_TITLE_LENGTH + " characters");
        }
        return trimmed;
    }

    public UUID getId() {
        return id;
    }

    public UUID getUserId() {
        return userId;
    }

    public UUID getDocumentId() {
        return documentId;
    }

    public String getTitle() {
        return title;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    @Override
    public String toString() {
        return "Conversation[id=" + id + ", userId=" + userId + ", documentId=" + documentId
                + ", updatedAt=" + updatedAt + "]";
    }
}
