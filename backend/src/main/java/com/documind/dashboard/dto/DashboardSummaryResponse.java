package com.documind.dashboard.dto;

import java.util.List;

/** Aggregated summary returned by {@code GET /api/v1/dashboard/summary} (docs/api-documentation.md, §6.3). */
public record DashboardSummaryResponse(
        long totalDocuments,
        long completedDocuments,
        long processingDocuments,
        long failedDocuments,
        long totalConversations,
        List<RecentConversationResponse> recentConversations) {

    public DashboardSummaryResponse {
        recentConversations = List.copyOf(recentConversations);
    }
}
