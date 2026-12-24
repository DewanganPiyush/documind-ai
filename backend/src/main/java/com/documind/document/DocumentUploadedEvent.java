package com.documind.document;

import java.util.UUID;

/**
 * Domain event published inside the upload transaction once a new document row is persisted.
 * Checkpoint 6 attaches the {@code AFTER_COMMIT} asynchronous processing dispatcher to this event.
 */
public record DocumentUploadedEvent(UUID documentId, UUID userId, String traceId) {
}
