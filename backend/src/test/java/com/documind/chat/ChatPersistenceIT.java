package com.documind.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.documind.common.persistence.DatabaseConstraints;
import com.documind.document.Document;
import com.documind.document.DocumentRepository;
import com.documind.rag.CitationSource;
import com.documind.support.AbstractIntegrationTest;
import com.documind.user.Role;
import com.documind.user.User;
import com.documind.user.UserRepository;
import jakarta.persistence.EntityManagerFactory;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.type.format.FormatMapper;
import org.hibernate.type.format.jackson.Jackson3JsonFormatMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Real PostgreSQL 17 integration tests for {@link Conversation}, {@link ChatMessage}, Jackson 3 JSONB
 * {@link CitationSource} round-trips, composite ownership foreign keys, cascades, microsecond timestamp ordering,
 * and optimistic-concurrency {@code updated_at} updates.
 */
class ChatPersistenceIT extends AbstractIntegrationTest {

    private static final String HASH_TEMPLATE = "$2a$10$abcdefghijklmnopqrstuuJ8tSxk0X1P0.mm4M8m2Wn8Vd3w2bF1e";

    @Autowired
    ConversationRepository conversations;

    @Autowired
    ChatMessageRepository messages;

    @Autowired
    DocumentRepository documents;

    @Autowired
    UserRepository users;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    EntityManagerFactory entityManagerFactory;

    private User userA;
    private User userB;
    private Document docA;
    private Document docB;

    @BeforeEach
    void setUp() {
        userA = users.saveAndFlush(User.newUser(
                "chat-a-" + UUID.randomUUID() + "@example.com", HASH_TEMPLATE, "User A", Role.USER));
        userB = users.saveAndFlush(User.newUser(
                "chat-b-" + UUID.randomUUID() + "@example.com", HASH_TEMPLATE, "User B", Role.USER));
        docA = saveDoc(userA.getId(), "handbook.pdf");
        docB = saveDoc(userB.getId(), "secret.pdf");
    }

    @AfterEach
    void tearDown() {
        if (userA != null && userA.getId() != null) {
            users.deleteById(userA.getId());
        }
        if (userB != null && userB.getId() != null) {
            users.deleteById(userB.getId());
        }
    }

    @Test
    void hibernateUsesJackson3JsonFormatMapper() {
        SessionFactoryImplementor sessionFactory = entityManagerFactory.unwrap(SessionFactoryImplementor.class);
        FormatMapper jsonFormatMapper = sessionFactory.getSessionFactoryOptions().getJsonFormatMapper();
        assertThat(jsonFormatMapper).isInstanceOf(Jackson3JsonFormatMapper.class);
    }

    @Test
    void persistsAndRetrievesAllDocumentsAndScopedConversations() {
        Instant createdAt = Instant.parse("2026-12-24T10:15:30.654321987Z");
        Instant expectedMicros = Instant.parse("2026-12-24T10:15:30.654321Z");

        Conversation allDocs = conversations.saveAndFlush(
                Conversation.create(userA.getId(), null, "All documents chat", createdAt));
        Conversation scoped = conversations.saveAndFlush(
                Conversation.create(userA.getId(), docA.getId(), "Handbook chat", createdAt));

        Conversation reloadedAll = conversations.findByIdAndUserId(allDocs.getId(), userA.getId()).orElseThrow();
        assertThat(reloadedAll.getUserId()).isEqualTo(userA.getId());
        assertThat(reloadedAll.getDocumentId()).isNull();
        assertThat(reloadedAll.getTitle()).isEqualTo("All documents chat");
        assertThat(reloadedAll.getCreatedAt()).isEqualTo(expectedMicros);
        assertThat(reloadedAll.getUpdatedAt()).isEqualTo(expectedMicros);

        Conversation reloadedScoped = conversations.findByIdAndUserId(scoped.getId(), userA.getId()).orElseThrow();
        assertThat(reloadedScoped.getDocumentId()).isEqualTo(docA.getId());

        // Rename and touch persist cleanly.
        Instant touchedAt = expectedMicros.plusSeconds(30);
        reloadedScoped.rename("Renamed handbook chat");
        reloadedScoped.touch(touchedAt);
        conversations.saveAndFlush(reloadedScoped);

        Conversation afterUpdate = conversations.findByIdAndUserId(scoped.getId(), userA.getId()).orElseThrow();
        assertThat(afterUpdate.getTitle()).isEqualTo("Renamed handbook chat");
        assertThat(afterUpdate.getUpdatedAt()).isEqualTo(touchedAt);
        assertThat(afterUpdate.getCreatedAt()).isEqualTo(expectedMicros);
    }

    @Test
    void roundTripsCitationSourcesAsJsonbWithEveryFieldAndImmutability() {
        Conversation conv = conversations.saveAndFlush(
                Conversation.create(userA.getId(), docA.getId(), "Citations test"));
        Instant t1 = Instant.parse("2026-12-24T11:00:00.123456Z");
        Instant t2 = t1.plus(1, ChronoUnit.MICROS);
        Instant t3 = t2.plus(1, ChronoUnit.MICROS);

        CitationSource source1 = new CitationSource(
                1,
                docA.getId(),
                "café \"handbook\" — 2026.pdf",
                4,
                5,
                0.873412,
                "Full-time staff get 24 days (€100 allowance) — \"annual leave\".");
        CitationSource source3 = new CitationSource(
                3,
                docA.getId(),
                "policy.pdf",
                12,
                12,
                0.712345,
                "Carry forward is capped at 5 days.");

        ChatMessage userMsg = messages.saveAndFlush(
                ChatMessage.userMessage(conv.getId(), "How much leave do I get?", t1));
        ChatMessage assistantMsg = messages.saveAndFlush(ChatMessage.assistantMessage(
                conv.getId(),
                "You receive 24 days [1] and may carry forward 5 days [3].",
                true,
                List.of(source1, source3),
                "llama3.2:3b",
                842,
                t2));
        ChatMessage abstentionMsg = messages.saveAndFlush(ChatMessage.assistantMessage(
                conv.getId(),
                "I couldn't find enough information in your documents to answer this question.",
                false,
                List.of(),
                "llama3.2:3b",
                125,
                t3));

        // Verify PostgreSQL stored sources as native JSONB.
        String pgType = jdbc.queryForObject(
                "SELECT pg_typeof(sources)::text FROM chat_messages WHERE id = ?",
                String.class,
                assistantMsg.getId());
        assertThat(pgType).isEqualTo("jsonb");

        // Reload via JPA and verify every field.
        ChatMessage loadedUser = messages.findById(userMsg.getId()).orElseThrow();
        assertThat(loadedUser.getRole()).isEqualTo(MessageRole.USER);
        assertThat(loadedUser.getAnswerFound()).isNull();
        assertThat(loadedUser.getSources()).isNull();
        assertThat(loadedUser.getModel()).isNull();
        assertThat(loadedUser.getLatencyMs()).isNull();
        assertThat(loadedUser.getCreatedAt()).isEqualTo(t1);

        ChatMessage loadedAssistant = messages.findById(assistantMsg.getId()).orElseThrow();
        assertThat(loadedAssistant.getRole()).isEqualTo(MessageRole.ASSISTANT);
        assertThat(loadedAssistant.getAnswerFound()).isTrue();
        assertThat(loadedAssistant.getModel()).isEqualTo("llama3.2:3b");
        assertThat(loadedAssistant.getLatencyMs()).isEqualTo(842);
        assertThat(loadedAssistant.getCreatedAt()).isEqualTo(t2);
        assertThat(loadedAssistant.getSources()).containsExactly(source1, source3);
        assertThatThrownBy(() -> loadedAssistant.getSources().add(source1))
                .isInstanceOf(UnsupportedOperationException.class);

        ChatMessage loadedAbstention = messages.findById(abstentionMsg.getId()).orElseThrow();
        assertThat(loadedAbstention.getAnswerFound()).isFalse();
        assertThat(loadedAbstention.getSources()).isNotNull().isEmpty();
        assertThatThrownBy(() -> loadedAbstention.getSources().add(source1))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void enforcesCompositeOwnershipForeignKey() {
        Conversation crossUser = Conversation.create(userA.getId(), docB.getId(), "Forbidden scope");

        assertThatThrownBy(() -> conversations.saveAndFlush(crossUser))
                .isInstanceOf(DataIntegrityViolationException.class)
                .satisfies(ex -> assertThat(DatabaseConstraints.isViolationOf(
                        (DataIntegrityViolationException) ex, "fk_conversations_document_owner"))
                        .as("Expected fk_conversations_document_owner violation, got: %s", ex.getMessage())
                        .isTrue());
    }

    @Test
    void documentDeletionCascadesToScopedConversationAndMessagesOnly() {
        Conversation allDocs = conversations.saveAndFlush(
                Conversation.create(userA.getId(), null, "All docs"));
        Conversation scoped = conversations.saveAndFlush(
                Conversation.create(userA.getId(), docA.getId(), "Scoped to docA"));
        Instant t = Instant.parse("2026-12-24T12:00:00Z");
        messages.saveAndFlush(ChatMessage.userMessage(allDocs.getId(), "All docs Q", t));
        messages.saveAndFlush(ChatMessage.userMessage(scoped.getId(), "DocA Q", t));

        documents.deleteById(docA.getId());
        documents.flush();

        assertThat(conversations.findById(scoped.getId())).isEmpty();
        assertThat(messages.findByConversationIdOrderByCreatedAtAscIdAsc(scoped.getId())).isEmpty();
        assertThat(conversations.findById(allDocs.getId())).isPresent();
        assertThat(messages.findByConversationIdOrderByCreatedAtAscIdAsc(allDocs.getId())).hasSize(1);
    }

    @Test
    void conversationDeleteIsOwnershipScopedAndCascadesToMessages() {
        Conversation conv = conversations.saveAndFlush(
                Conversation.create(userA.getId(), docA.getId(), "Delete me"));
        messages.saveAndFlush(ChatMessage.userMessage(
                conv.getId(), "Question", Instant.parse("2026-12-24T12:00:00Z")));

        assertThat(conversations.deleteByIdAndUserId(conv.getId(), userB.getId())).isZero();
        assertThat(conversations.findById(conv.getId())).isPresent();
        assertThat(messages.findByConversationIdOrderByCreatedAtAscIdAsc(conv.getId())).hasSize(1);

        assertThat(conversations.deleteByIdAndUserId(conv.getId(), userA.getId())).isEqualTo(1);
        assertThat(conversations.findById(conv.getId())).isEmpty();
        assertThat(messages.findByConversationIdOrderByCreatedAtAscIdAsc(conv.getId())).isEmpty();
    }

    @Test
    void maintainsMicrosecondTimestampPrecisionOrderingPaginationAndIdTieBreaking() {
        Conversation conv = conversations.saveAndFlush(
                Conversation.create(userA.getId(), null, "Ordering test"));
        Instant base = Instant.parse("2026-12-24T12:30:00.123456Z");

        // Six messages separated by 1 microsecond verify precision does not collapse adjacent timestamps.
        ChatMessage m1 = messages.saveAndFlush(ChatMessage.userMessage(
                conv.getId(), "Q1", base.plusNanos(999))); // truncates to base
        ChatMessage m2 = messages.saveAndFlush(ChatMessage.assistantMessage(
                conv.getId(), "A1", false, List.of(), "m", 10, base.plus(1, ChronoUnit.MICROS)));
        ChatMessage m3 = messages.saveAndFlush(ChatMessage.userMessage(
                conv.getId(), "Q2", base.plus(2, ChronoUnit.MICROS)));
        ChatMessage m4 = messages.saveAndFlush(ChatMessage.assistantMessage(
                conv.getId(), "A2", false, List.of(), "m", 11, base.plus(3, ChronoUnit.MICROS)));
        // m5 and m6 share the exact same microsecond timestamp to exercise deterministic ID tie-breaking.
        Instant tied = base.plus(4, ChronoUnit.MICROS);
        ChatMessage m5 = messages.saveAndFlush(ChatMessage.userMessage(conv.getId(), "Q3a", tied));
        ChatMessage m6 = messages.saveAndFlush(ChatMessage.assistantMessage(
                conv.getId(), "Q3b", false, List.of(), "m", 12, tied));

        List<ChatMessage> tiedAsc = List.of(m5, m6).stream()
                .sorted(Comparator.comparing(m -> m.getId().toString()))
                .toList();
        ChatMessage tieFirst = tiedAsc.get(0);
        ChatMessage tieSecond = tiedAsc.get(1);

        List<ChatMessage> allAsc = messages.findByConversationIdOrderByCreatedAtAscIdAsc(conv.getId());
        assertThat(allAsc).extracting(ChatMessage::getId).containsExactly(
                m1.getId(), m2.getId(), m3.getId(), m4.getId(), tieFirst.getId(), tieSecond.getId());
        assertThat(m1.getCreatedAt()).isEqualTo(base);
        assertThat(m2.getCreatedAt()).isAfter(m1.getCreatedAt());
        assertThat(m3.getCreatedAt()).isAfter(m2.getCreatedAt());

        Page<ChatMessage> page0 = messages.findByConversationIdOrderByCreatedAtAscIdAsc(
                conv.getId(), PageRequest.of(0, 2));
        Page<ChatMessage> page1 = messages.findByConversationIdOrderByCreatedAtAscIdAsc(
                conv.getId(), PageRequest.of(1, 2));
        Page<ChatMessage> page2 = messages.findByConversationIdOrderByCreatedAtAscIdAsc(
                conv.getId(), PageRequest.of(2, 2));
        assertThat(page0.getContent()).extracting(ChatMessage::getId).containsExactly(m1.getId(), m2.getId());
        assertThat(page1.getContent()).extracting(ChatMessage::getId).containsExactly(m3.getId(), m4.getId());
        assertThat(page2.getContent()).extracting(ChatMessage::getId)
                .containsExactly(tieFirst.getId(), tieSecond.getId());

        List<ChatMessage> recent4 = messages.findTop4ByConversationIdOrderByCreatedAtDescIdDesc(conv.getId());
        assertThat(recent4).extracting(ChatMessage::getId)
                .containsExactly(tieSecond.getId(), tieFirst.getId(), m4.getId(), m3.getId());

        ChatMessage latest = messages.findFirstByConversationIdOrderByCreatedAtDescIdDesc(conv.getId()).orElseThrow();
        assertThat(latest.getId()).isEqualTo(tieSecond.getId());
    }

    @Test
    void enforcesOwnershipAndTopFiveOrderingOnConversationQueries() {
        Instant base = Instant.parse("2026-12-24T13:00:00Z");
        Conversation c1 = conversations.saveAndFlush(Conversation.create(userA.getId(), null, "C1", base.plusSeconds(1)));
        Conversation c2 = conversations.saveAndFlush(Conversation.create(userA.getId(), null, "C2", base.plusSeconds(2)));
        Conversation c3 = conversations.saveAndFlush(Conversation.create(userA.getId(), null, "C3", base.plusSeconds(3)));
        Conversation c4 = conversations.saveAndFlush(Conversation.create(userA.getId(), null, "C4", base.plusSeconds(4)));
        Conversation c5 = conversations.saveAndFlush(Conversation.create(userA.getId(), null, "C5", base.plusSeconds(5)));
        Conversation c6 = conversations.saveAndFlush(Conversation.create(userA.getId(), null, "C6", base.plusSeconds(6)));
        Conversation c7 = conversations.saveAndFlush(Conversation.create(userA.getId(), null, "C7", base.plusSeconds(6)));
        Conversation otherUserConv = conversations.saveAndFlush(
                Conversation.create(userB.getId(), docB.getId(), "User B", base.plusSeconds(100)));

        assertThat(conversations.findByIdAndUserId(c1.getId(), userB.getId())).isEmpty();
        assertThat(conversations.findByIdAndUserId(otherUserConv.getId(), userA.getId())).isEmpty();
        assertThat(conversations.countByUserId(userA.getId())).isEqualTo(7);
        assertThat(conversations.countByUserId(userB.getId())).isEqualTo(1);

        Page<Conversation> page = conversations.findByUserId(userA.getId(), PageRequest.of(0, 3));
        assertThat(page.getTotalElements()).isEqualTo(7);
        assertThat(page.getContent()).hasSize(3);

        List<UUID> tiedIdsAsc = List.of(c6.getId(), c7.getId()).stream()
                .sorted(Comparator.comparing(UUID::toString))
                .toList();
        List<Conversation> top5 = conversations.findTop5ByUserIdOrderByUpdatedAtDescIdAsc(userA.getId());
        assertThat(top5).extracting(Conversation::getId).containsExactly(
                tiedIdsAsc.get(0), tiedIdsAsc.get(1), c5.getId(), c4.getId(), c3.getId());
        assertThat(top5).extracting(Conversation::getId).doesNotContain(c1.getId(), c2.getId(), otherUserConv.getId());
    }

    @Test
    void conditionalUpdatedAtUpdateEnforcesOptimisticConcurrencyAndMonotonicity() {
        Instant initial = Instant.parse("2026-12-24T14:00:00.123456Z");
        Conversation conv = conversations.saveAndFlush(
                Conversation.create(userA.getId(), null, "Initial title", initial));

        // Wrong owner fails with 0 rows.
        assertThat(conversations.advanceUpdatedAtIfUnchanged(conv.getId(), userB.getId(), initial)).isZero();

        // Matching timestamp succeeds and advances updated_at monotonically.
        assertThat(conversations.advanceUpdatedAtIfUnchanged(conv.getId(), userA.getId(), initial)).isEqualTo(1);
        Instant afterFirst = conversations.findById(conv.getId()).orElseThrow().getUpdatedAt();
        assertThat(afterFirst).isAfter(initial);

        // Stale timestamp fails with 0 rows.
        assertThat(conversations.advanceUpdatedAtIfUnchanged(conv.getId(), userA.getId(), initial)).isZero();

        // Future expectedUpdatedAt still advances monotonically by 1 microsecond (+ title update).
        Instant future = Instant.now().plus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MICROS);
        Conversation refreshed = conversations.findById(conv.getId()).orElseThrow();
        refreshed.touch(future);
        conversations.saveAndFlush(refreshed);

        assertThat(conversations.advanceUpdatedAtAndTitleIfUnchanged(
                conv.getId(), userA.getId(), future, "Auto title")).isEqualTo(1);
        Conversation afterFuture = conversations.findById(conv.getId()).orElseThrow();
        assertThat(afterFuture.getTitle()).isEqualTo("Auto title");
        assertThat(afterFuture.getUpdatedAt()).isEqualTo(future.plus(1, ChronoUnit.MICROS));
    }

    private Document saveDoc(UUID userId, String filename) {
        return documents.saveAndFlush(Document.newUploaded(
                userId, filename, UUID.randomUUID() + ".pdf", "application/pdf", 100L,
                UUID.randomUUID().toString().replace("-", "").repeat(2)));
    }
}
