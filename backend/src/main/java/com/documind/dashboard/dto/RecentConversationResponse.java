package com.documind.dashboard.dto;

import java.time.Instant;
import java.util.UUID;

/** Summary row for a recently updated conversation shown on the dashboard. */
public record RecentConversationResponse(
        UUID id,
        String title,
        UUID documentId,
        String documentName,
        Instant updatedAt) {
}
