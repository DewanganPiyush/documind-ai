package com.documind.dashboard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.documind.chat.Conversation;
import com.documind.chat.ConversationRepository;
import com.documind.dashboard.dto.DashboardSummaryResponse;
import com.documind.dashboard.dto.RecentConversationResponse;
import com.documind.document.DocumentNameView;
import com.documind.document.DocumentRepository;
import com.documind.document.DocumentStatus;
import com.documind.document.DocumentStatusCount;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DashboardServiceTest {

    @Test
    void aggregatesCountsAndBatchResolvesRecentConversationDocumentNames() {
        DocumentRepository documents = mock(DocumentRepository.class);
        ConversationRepository conversations = mock(ConversationRepository.class);
        DashboardService service = new DashboardService(documents, conversations);

        UUID userId = UUID.randomUUID();
        UUID doc1 = UUID.randomUUID();
        UUID doc2 = UUID.randomUUID();
        Instant now = Instant.parse("2026-12-24T12:00:00Z");

        when(documents.countByStatusForUser(userId)).thenReturn(List.of(
                new DocumentStatusCount(DocumentStatus.COMPLETED, 9),
                new DocumentStatusCount(DocumentStatus.UPLOADED, 2),
                new DocumentStatusCount(DocumentStatus.PROCESSING, 1),
                new DocumentStatusCount(DocumentStatus.FAILED, 3)));
        when(conversations.countByUserId(userId)).thenReturn(7L);
        when(conversations.findTop5ByUserIdOrderByUpdatedAtDescIdAsc(userId)).thenReturn(List.of(
                Conversation.create(userId, doc1, "C1", now),
                Conversation.create(userId, doc2, "C2", now.minusSeconds(1)),
                Conversation.create(userId, null, "C3", now.minusSeconds(2)),
                Conversation.create(userId, doc1, "C4", now.minusSeconds(3)),
                Conversation.create(userId, null, "C5", now.minusSeconds(4))));
        when(documents.findNamesByUserIdAndIdIn(eq(userId), anyList())).thenReturn(List.of(
                new DocumentNameView(doc1, "handbook.pdf"),
                new DocumentNameView(doc2, "security.pdf")));

        DashboardSummaryResponse summary = service.getSummary(userId);
        assertThat(summary.totalDocuments()).isEqualTo(15);
        assertThat(summary.completedDocuments()).isEqualTo(9);
        assertThat(summary.processingDocuments()).isEqualTo(3);
        assertThat(summary.failedDocuments()).isEqualTo(3);
        assertThat(summary.totalConversations()).isEqualTo(7);
        assertThat(summary.recentConversations()).extracting(RecentConversationResponse::documentName)
                .containsExactly("handbook.pdf", "security.pdf", null, "handbook.pdf", null);

        verify(documents, times(1)).findNamesByUserIdAndIdIn(eq(userId), eq(List.of(doc1, doc2)));
    }

    @Test
    void returnsZeroCountsAndSkipsNameLookupForNewUser() {
        DocumentRepository documents = mock(DocumentRepository.class);
        ConversationRepository conversations = mock(ConversationRepository.class);
        DashboardService service = new DashboardService(documents, conversations);

        UUID userId = UUID.randomUUID();
        when(documents.countByStatusForUser(userId)).thenReturn(List.of());
        when(conversations.countByUserId(userId)).thenReturn(0L);
        when(conversations.findTop5ByUserIdOrderByUpdatedAtDescIdAsc(userId)).thenReturn(List.of());

        DashboardSummaryResponse summary = service.getSummary(userId);
        assertThat(summary.totalDocuments()).isZero();
        assertThat(summary.completedDocuments()).isZero();
        assertThat(summary.processingDocuments()).isZero();
        assertThat(summary.failedDocuments()).isZero();
        assertThat(summary.totalConversations()).isZero();
        assertThat(summary.recentConversations()).isEmpty();
        verify(documents, never()).findNamesByUserIdAndIdIn(eq(userId), anyList());
    }
}
