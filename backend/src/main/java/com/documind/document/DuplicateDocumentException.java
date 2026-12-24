package com.documind.document;

import com.documind.common.exception.ApiException;
import com.documind.common.exception.ErrorCode;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Thrown when a user uploads a PDF whose SHA-256 hash already exists for that user. */
public class DuplicateDocumentException extends ApiException {

    private final UUID existingDocumentId;

    public DuplicateDocumentException(UUID existingDocumentId) {
        super(ErrorCode.DUPLICATE_DOCUMENT);
        this.existingDocumentId = Objects.requireNonNull(existingDocumentId, "existingDocumentId must not be null");
    }

    public UUID existingDocumentId() {
        return existingDocumentId;
    }

    @Override
    public Map<String, Object> properties() {
        return Map.of("existingDocumentId", existingDocumentId.toString());
    }
}
