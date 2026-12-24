package com.documind.ingestion;

import java.util.UUID;

/**
 * Thrown when a processing worker detects that it no longer owns its document's lease (the lease expired,
 * was recovered, or was claimed by a newer attempt). Callers must abort immediately and write nothing.
 */
public class LeaseLostException extends RuntimeException {

    private final UUID documentId;
    private final UUID attemptId;

    public LeaseLostException(UUID documentId, UUID attemptId) {
        super("Lost processing lease for document %s (attempt %s)".formatted(documentId, attemptId));
        this.documentId = documentId;
        this.attemptId = attemptId;
    }

    public UUID documentId() {
        return documentId;
    }

    public UUID attemptId() {
        return attemptId;
    }
}
