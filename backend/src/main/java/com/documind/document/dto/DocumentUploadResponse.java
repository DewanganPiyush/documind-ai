package com.documind.document.dto;

import com.documind.document.Document;
import com.documind.document.DocumentStatus;
import java.time.Instant;
import java.util.UUID;

/** Response body returned with {@code 202 Accepted} from {@code POST /api/v1/documents/upload}. */
public record DocumentUploadResponse(
        UUID id,
        String originalFilename,
        long sizeBytes,
        DocumentStatus status,
        Instant createdAt) {

    public static DocumentUploadResponse from(Document document) {
        return new DocumentUploadResponse(
                document.getId(),
                document.getOriginalFilename(),
                document.getSizeBytes(),
                document.getStatus(),
                document.getCreatedAt());
    }
}
