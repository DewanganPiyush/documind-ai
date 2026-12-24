package com.documind.document.dto;

import com.documind.document.Document;
import com.documind.document.DocumentStatus;
import java.time.Instant;
import java.util.UUID;

/** Summary item returned in paged {@code GET /api/v1/documents} responses (docs/api-documentation.md, §6.2). */
public record DocumentSummaryResponse(
        UUID id,
        String originalFilename,
        long sizeBytes,
        DocumentStatus status,
        Integer pageCount,
        Integer chunkCount,
        String embeddingModel,
        boolean reindexRequired,
        String failureReason,
        Instant createdAt,
        Instant updatedAt) {

    public static DocumentSummaryResponse from(Document document, String embeddingModel, boolean reindexRequired) {
        return new DocumentSummaryResponse(
                document.getId(),
                document.getOriginalFilename(),
                document.getSizeBytes(),
                document.getStatus(),
                document.getPageCount(),
                document.getChunkCount(),
                embeddingModel,
                reindexRequired,
                document.getFailureReason(),
                document.getCreatedAt(),
                document.getUpdatedAt());
    }
}
