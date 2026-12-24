package com.documind.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.documind.rag.CitationSource;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ChatEntityTest {

    @Test
    void conversationTruncatesTimestampsToMicrosAndValidatesTitle() {
        UUID userId = UUID.randomUUID();
        UUID docId = UUID.randomUUID();
        Instant nanos = Instant.parse("2026-12-24T12:00:00.123456789Z");
        Instant micros = Instant.parse("2026-12-24T12:00:00.123456Z");

        Conversation conversation = Conversation.create(userId, docId, "  Leave Policy  ", nanos);
        assertThat(conversation.getUserId()).isEqualTo(userId);
        assertThat(conversation.getDocumentId()).isEqualTo(docId);
        assertThat(conversation.getTitle()).isEqualTo("Leave Policy");
        assertThat(conversation.getCreatedAt()).isEqualTo(micros);
        assertThat(conversation.getUpdatedAt()).isEqualTo(micros);

        conversation.rename("  Updated Title  ");
        assertThat(conversation.getTitle()).isEqualTo("Updated Title");

        Instant laterNanos = Instant.parse("2026-12-24T12:00:01.987654321Z");
        conversation.touch(laterNanos);
        assertThat(conversation.getUpdatedAt()).isEqualTo(Instant.parse("2026-12-24T12:00:01.987654Z"));
        assertThat(conversation.getCreatedAt()).isEqualTo(micros);

        assertThatThrownBy(() -> Conversation.create(null, docId, "Title", nanos))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> Conversation.create(userId, docId, "   ", nanos))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Conversation.create(userId, docId, "a".repeat(201), nanos))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Conversation.create(userId, docId, "Title", null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> conversation.rename(" "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> conversation.touch(null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void chatMessageIsImmutableTruncatesTimestampsAndOmitsContentFromToString() {
        UUID conversationId = UUID.randomUUID();
        Instant nanos = Instant.parse("2026-12-24T12:00:00.123456789Z");
        Instant micros = Instant.parse("2026-12-24T12:00:00.123456Z");

        ChatMessage user = ChatMessage.userMessage(conversationId, "Private user question?", nanos);
        assertThat(user.getRole()).isEqualTo(MessageRole.USER);
        assertThat(user.getAnswerFound()).isNull();
        assertThat(user.getSources()).isNull();
        assertThat(user.getModel()).isNull();
        assertThat(user.getLatencyMs()).isNull();
        assertThat(user.getCreatedAt()).isEqualTo(micros);
        assertThat(user.toString()).doesNotContain("Private user question?");

        CitationSource source = new CitationSource(
                2, UUID.randomUUID(), "handbook.pdf", 3, 4, 0.87, "Annual leave is 24 days.");
        List<CitationSource> mutable = new ArrayList<>(List.of(source));
        ChatMessage assistant = ChatMessage.assistantMessage(
                conversationId, "Answer text [2].", true, mutable, "llama3.2:3b", 412, nanos);
        mutable.clear();

        assertThat(assistant.getRole()).isEqualTo(MessageRole.ASSISTANT);
        assertThat(assistant.getAnswerFound()).isTrue();
        assertThat(assistant.getSources()).containsExactly(source);
        assertThat(assistant.getModel()).isEqualTo("llama3.2:3b");
        assertThat(assistant.getLatencyMs()).isEqualTo(412);
        assertThat(assistant.getCreatedAt()).isEqualTo(micros);
        assertThat(assistant.toString()).doesNotContain("Answer text");
        assertThatThrownBy(() -> assistant.getSources().add(source))
                .isInstanceOf(UnsupportedOperationException.class);

        assertThatThrownBy(() -> ChatMessage.userMessage(null, "Q", nanos))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> ChatMessage.userMessage(conversationId, "  ", nanos))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ChatMessage.userMessage(conversationId, "Q", null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> ChatMessage.assistantMessage(conversationId, "A", true, null, "m", 1, nanos))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> ChatMessage.assistantMessage(conversationId, "A", true, List.of(), "m", -1, nanos))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ChatMessage.assistantMessage(
                conversationId, "A", true, List.of(), "x".repeat(101), 1, nanos))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
