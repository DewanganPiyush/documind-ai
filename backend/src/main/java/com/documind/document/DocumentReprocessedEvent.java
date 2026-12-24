package com.documind.document;

import java.util.UUID;

/**
 * Domain event published inside the reprocess transaction once a document is reset to {@code UPLOADED}.
 * Dispatched asynchronously only after the transaction commits.
 */
public record DocumentReprocessedEvent(UUID documentId, UUID userId, String traceId) {
}
