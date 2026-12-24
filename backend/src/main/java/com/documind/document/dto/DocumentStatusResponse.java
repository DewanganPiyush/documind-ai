package com.documind.document.dto;

import com.documind.document.Document;
import com.documind.document.DocumentStatus;
import com.documind.document.DocumentStatusView;
import java.time.Instant;
import java.util.UUID;

/** Lightweight response returned by status polling and {@code POST /api/v1/documents/{id}/reprocess}. */
public record DocumentStatusResponse(
        UUID id,
        DocumentStatus status,
        String failureReason,
        Instant updatedAt) {

    public static DocumentStatusResponse from(Document document) {
        return new DocumentStatusResponse(
                document.getId(),
                document.getStatus(),
                document.getFailureReason(),
                document.getUpdatedAt());
    }

    public static DocumentStatusResponse from(DocumentStatusView view) {
        return new DocumentStatusResponse(
                view.id(),
                view.status(),
                view.failureReason(),
                view.updatedAt());
    }
}
