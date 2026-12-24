package com.documind.document;

import java.util.UUID;

/**
 * Domain event published inside the delete transaction once a document row is removed.
 * {@link FileDeletionListener} deletes the physical file only after the transaction commits.
 */
public record DocumentDeletedEvent(UUID documentId, UUID userId, String storageKey, String traceId) {
}
