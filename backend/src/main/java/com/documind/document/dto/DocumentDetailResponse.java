package com.documind.document.dto;

import com.documind.document.Document;
import com.documind.document.DocumentStatus;
import java.time.Instant;
import java.util.UUID;

/** Full metadata returned by {@code GET /api/v1/documents/{id}} (docs/api-documentation.md, §6.3). */
public record DocumentDetailResponse(
        UUID id,
        String originalFilename,
        long sizeBytes,
        DocumentStatus status,
        Integer pageCount,
        Integer chunkCount,
        String embeddingModel,
        boolean reindexRequired,
        int processingAttempts,
        String failureReason,
        Instant processingStartedAt,
        Instant processingCompletedAt,
        Instant createdAt,
        Instant updatedAt) {

    public static DocumentDetailResponse from(Document document, String embeddingModel, boolean reindexRequired) {
        return new DocumentDetailResponse(
                document.getId(),
                document.getOriginalFilename(),
                document.getSizeBytes(),
                document.getStatus(),
                document.getPageCount(),
                document.getChunkCount(),
                embeddingModel,
                reindexRequired,
                document.getProcessingAttemptCount(),
                document.getFailureReason(),
                document.getProcessingStartedAt(),
                document.getProcessingCompletedAt(),
                document.getCreatedAt(),
                document.getUpdatedAt());
    }
}
