package com.documind.document;

import java.time.Instant;
import java.util.UUID;

/** Lightweight projection returned for status polling without loading full document metadata. */
public record DocumentStatusView(UUID id, DocumentStatus status, String failureReason, Instant updatedAt) {
}
