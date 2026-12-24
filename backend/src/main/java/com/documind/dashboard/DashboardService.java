package com.documind.dashboard;

import com.documind.chat.Conversation;
import com.documind.chat.ConversationRepository;
import com.documind.dashboard.dto.DashboardSummaryResponse;
import com.documind.dashboard.dto.RecentConversationResponse;
import com.documind.document.DocumentNameView;
import com.documind.document.DocumentRepository;
import com.documind.document.DocumentStatusCount;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Ownership-scoped dashboard summary using database-side {@code GROUP BY} aggregation and a single batch lookup
 * for recent conversation document names (avoiding N+1 queries and in-memory record loading).
 */
@Service
public class DashboardService {

    private final DocumentRepository documents;
    private final ConversationRepository conversations;

    public DashboardService(DocumentRepository documents, ConversationRepository conversations) {
        this.documents = Objects.requireNonNull(documents, "documents must not be null");
        this.conversations = Objects.requireNonNull(conversations, "conversations must not be null");
    }

    @Transactional(readOnly = true)
    public DashboardSummaryResponse getSummary(UUID userId) {
        Objects.requireNonNull(userId, "userId must not be null");

        long total = 0;
        long completed = 0;
        long processing = 0;
        long failed = 0;

        for (DocumentStatusCount row : documents.countByStatusForUser(userId)) {
            long count = row.count();
            total += count;
            switch (row.status()) {
                case COMPLETED -> completed += count;
                case UPLOADED, PROCESSING -> processing += count;
                case FAILED -> failed += count;
            }
        }

        long totalConversations = conversations.countByUserId(userId);
        List<Conversation> recent = conversations.findTop5ByUserIdOrderByUpdatedAtDescIdAsc(userId);

        List<UUID> documentIds = recent.stream()
                .map(Conversation::getDocumentId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        Map<UUID, String> documentNames = documentIds.isEmpty()
                ? Map.of()
                : documents.findNamesByUserIdAndIdIn(userId, documentIds).stream()
                        .collect(Collectors.toMap(DocumentNameView::id, DocumentNameView::originalFilename));

        List<RecentConversationResponse> recentResponses = recent.stream()
                .map(conv -> new RecentConversationResponse(
                        conv.getId(),
                        conv.getTitle(),
                        conv.getDocumentId(),
                        documentNames.get(conv.getDocumentId()),
                        conv.getUpdatedAt()))
                .toList();

        return new DashboardSummaryResponse(total, completed, processing, failed, totalConversations, recentResponses);
    }
}
