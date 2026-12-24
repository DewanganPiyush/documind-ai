package com.documind.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.documind.chat.dto.AskQuestionResponse;
import com.documind.chat.dto.ConversationResponse;
import com.documind.chat.dto.CreateConversationRequest;
import com.documind.common.exception.ValidationFailedException;
import com.documind.common.web.PageResponse;
import com.documind.document.Document;
import com.documind.document.DocumentNameView;
import com.documind.document.DocumentNotFoundException;
import com.documind.document.DocumentNotReadyException;
import com.documind.document.DocumentReindexRequiredException;
import com.documind.document.DocumentRepository;
import com.documind.document.DocumentStatus;
import com.documind.rag.ActiveEmbeddingProfile;
import com.documind.rag.AiProperties;
import com.documind.rag.AiProviderTimeoutException;
import com.documind.rag.AiProviderUnavailableException;
import com.documind.rag.ChatTurn;
import com.documind.rag.CitationSource;
import com.documind.rag.EmbeddingProfile;
import com.documind.rag.RagAnswer;
import com.documind.rag.RagProperties;
import com.documind.rag.RagService;
import java.lang.reflect.Field;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

class ConversationServiceTest {

    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID DOC_ID = UUID.randomUUID();
    private static final UUID CONV_ID = UUID.randomUUID();
    private static final long ACTIVE_PROFILE_ID = 7L;
    private static final Instant FIXED_NOW = Instant.parse("2026-12-24T12:00:00.123456Z");

    private ConversationRepository conversations;
    private ChatMessageRepository messages;
    private DocumentRepository documents;
    private RagService ragService;
    private RecordingTransactionManager txManager;
    private ConversationService service;

    @BeforeEach
    void setUp() {
        conversations = mock(ConversationRepository.class);
        messages = mock(ChatMessageRepository.class);
        documents = mock(DocumentRepository.class);
        ragService = mock(RagService.class);
        txManager = new RecordingTransactionManager();

        ActiveEmbeddingProfile activeProfile = new ActiveEmbeddingProfile(new EmbeddingProfile(
                ACTIVE_PROFILE_ID, "ollama", "nomic-embed-text", "sha256:abc", 768,
                "search_document: ", "doc-v1", "search_query: ", "query-v1"));
        RagProperties ragProps = new RagProperties(
                5, 0.55, 8000, 4, true, 300, 1, Duration.ofSeconds(1), "CANARY");
        AiProperties aiProps = new AiProperties("ollama", "ollama");
        MockEnvironment env = new MockEnvironment()
                .withProperty("spring.ai.ollama.chat.options.model", "llama3.2:3b");

        service = new ConversationService(
                conversations, messages, documents, activeProfile, ragService, ragProps, aiProps, env,
                txManager, Clock.fixed(FIXED_NOW, ZoneOffset.UTC));
    }

    @Test
    void createsAllDocumentsAndScopedConversationsAndDefaultsTitle() {
        when(conversations.saveAndFlush(any(Conversation.class))).thenAnswer(inv -> {
            Conversation c = inv.getArgument(0);
            setField(c, "id", CONV_ID);
            return c;
        });

        ConversationResponse allDocs = service.create(USER_ID, new CreateConversationRequest("   ", null));
        assertThat(allDocs.id()).isEqualTo(CONV_ID);
        assertThat(allDocs.documentId()).isNull();
        assertThat(allDocs.documentName()).isNull();
        assertThat(allDocs.title()).isEqualTo(ConversationService.DEFAULT_TITLE);
        verifyNoInteractions(documents);

        Document readyDoc = documentWith(DOC_ID, USER_ID, "handbook.pdf", DocumentStatus.COMPLETED, ACTIVE_PROFILE_ID);
        when(documents.findByIdAndUserId(DOC_ID, USER_ID)).thenReturn(Optional.of(readyDoc));

        ConversationResponse scoped = service.create(USER_ID, new CreateConversationRequest("  Policy Q&A  ", DOC_ID));
        assertThat(scoped.documentId()).isEqualTo(DOC_ID);
        assertThat(scoped.documentName()).isEqualTo("handbook.pdf");
        assertThat(scoped.title()).isEqualTo("Policy Q&A");
    }

    @Test
    void rejectsMissingUnownedNotReadyAndReindexRequiredDocumentsOnCreate() {
        when(documents.findByIdAndUserId(DOC_ID, USER_ID)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.create(USER_ID, new CreateConversationRequest("T", DOC_ID)))
                .isInstanceOf(DocumentNotFoundException.class);

        when(documents.findByIdAndUserId(DOC_ID, USER_ID))
                .thenReturn(Optional.of(documentWith(DOC_ID, USER_ID, "a.pdf", DocumentStatus.PROCESSING, null)));
        assertThatThrownBy(() -> service.create(USER_ID, new CreateConversationRequest("T", DOC_ID)))
                .isInstanceOf(DocumentNotReadyException.class);

        when(documents.findByIdAndUserId(DOC_ID, USER_ID))
                .thenReturn(Optional.of(documentWith(DOC_ID, USER_ID, "a.pdf", DocumentStatus.COMPLETED, 999L)));
        assertThatThrownBy(() -> service.create(USER_ID, new CreateConversationRequest("T", DOC_ID)))
                .isInstanceOf(DocumentReindexRequiredException.class);
    }

    @Test
    void listsConversationsWithSingleBatchDocumentNameLookupAndValidatesPagination() {
        UUID doc2 = UUID.randomUUID();
        Conversation c1 = conversationWith(UUID.randomUUID(), USER_ID, DOC_ID, "One", FIXED_NOW);
        Conversation c2 = conversationWith(UUID.randomUUID(), USER_ID, doc2, "Two", FIXED_NOW.minusSeconds(1));
        Conversation c3 = conversationWith(UUID.randomUUID(), USER_ID, null, "All", FIXED_NOW.minusSeconds(2));

        when(conversations.findByUserId(eq(USER_ID), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(c1, c2, c3)));
        when(documents.findNamesByUserIdAndIdIn(eq(USER_ID), anyList()))
                .thenReturn(List.of(new DocumentNameView(DOC_ID, "one.pdf"), new DocumentNameView(doc2, "two.pdf")));

        PageResponse<ConversationResponse> page = service.list(USER_ID, "0", "20");
        assertThat(page.content()).extracting(ConversationResponse::documentName)
                .containsExactly("one.pdf", "two.pdf", null);
        verify(documents, times(1)).findNamesByUserIdAndIdIn(eq(USER_ID), anyList());

        assertThatThrownBy(() -> service.list(USER_ID, "-1", "20"))
                .isInstanceOf(ValidationFailedException.class);
        assertThatThrownBy(() -> service.list(USER_ID, "0", "101"))
                .isInstanceOf(ValidationFailedException.class);
        assertThatThrownBy(() -> service.getMessages(USER_ID, CONV_ID, "abc", "50"))
                .isInstanceOf(ValidationFailedException.class);
    }

    @Test
    void askQuestionRunsRagOutsideTransactionsAutoTitlesAndOrdersTimestampsStrictly() {
        Conversation conv = conversationWith(CONV_ID, USER_ID, null, ConversationService.DEFAULT_TITLE, FIXED_NOW);
        when(conversations.findByIdAndUserId(CONV_ID, USER_ID)).thenReturn(Optional.of(conv));
        when(messages.findTop4ByConversationIdOrderByCreatedAtDescIdDesc(CONV_ID)).thenReturn(List.of());
        when(messages.findFirstByConversationIdOrderByCreatedAtDescIdDesc(CONV_ID)).thenReturn(Optional.empty());

        String longQuestion = "How many days of paid annual leave do full-time employees receive every calendar year?";
        when(conversations.advanceUpdatedAtAndTitleIfUnchanged(
                eq(CONV_ID), eq(USER_ID), eq(FIXED_NOW), eq(ConversationService.buildAutoTitle(longQuestion))))
                .thenReturn(1);

        CitationSource src = new CitationSource(1, DOC_ID, "handbook.pdf", 2, 2, 0.91, "24 days annual leave.");
        when(ragService.answer(eq(USER_ID), isNull(), eq(longQuestion), eq(List.of()))).thenAnswer(inv -> {
            txManager.events.add("RAG_CALL");
            return new RagAnswer("24 days [1].", true, List.of(src), true, 1, 1, 0);
        });
        when(messages.saveAndFlush(any(ChatMessage.class))).thenAnswer(inv -> {
            ChatMessage m = inv.getArgument(0);
            setField(m, "id", UUID.randomUUID());
            return m;
        });

        AskQuestionResponse response = service.askQuestion(USER_ID, CONV_ID, longQuestion);

        // Read TX committed BEFORE RAG, write TX opened AFTER RAG.
        assertThat(txManager.events).containsExactly(
                "READ_BEGIN", "READ_COMMIT", "RAG_CALL", "WRITE_BEGIN", "WRITE_COMMIT");
        assertThat(ConversationService.buildAutoTitle(longQuestion).length()).isLessThanOrEqualTo(60);
        assertThat(response.userMessage().createdAt()).isEqualTo(FIXED_NOW);
        assertThat(response.assistantMessage().createdAt()).isEqualTo(FIXED_NOW.plus(1, ChronoUnit.MICROS));
        assertThat(response.assistantMessage().sources()).containsExactly(src);
    }

    @Test
    void reversesRecentHistoryPreservesExplicitTitleAndPlacesNewUserMessageAfterLatest() {
        Conversation conv = conversationWith(CONV_ID, USER_ID, null, "Explicit Title", FIXED_NOW);
        Instant latestTs = FIXED_NOW.plusSeconds(10);
        ChatMessage newest = ChatMessage.assistantMessage(
                CONV_ID, "Second answer", false, List.of(), "llama3.2:3b", 10, latestTs);
        ChatMessage older = ChatMessage.userMessage(CONV_ID, "First question", latestTs.minusSeconds(1));

        when(conversations.findByIdAndUserId(CONV_ID, USER_ID)).thenReturn(Optional.of(conv));
        when(messages.findTop4ByConversationIdOrderByCreatedAtDescIdDesc(CONV_ID))
                .thenReturn(List.of(newest, older));
        when(messages.findFirstByConversationIdOrderByCreatedAtDescIdDesc(CONV_ID))
                .thenReturn(Optional.of(newest));
        when(conversations.advanceUpdatedAtIfUnchanged(CONV_ID, USER_ID, FIXED_NOW)).thenReturn(1);
        when(ragService.answer(eq(USER_ID), isNull(), eq("Follow up?"), anyList()))
                .thenReturn(new RagAnswer("Not found.", false, List.of(), false, 0, 0, 0));
        when(messages.saveAndFlush(any(ChatMessage.class))).thenAnswer(inv -> {
            ChatMessage m = inv.getArgument(0);
            setField(m, "id", UUID.randomUUID());
            return m;
        });

        AskQuestionResponse response = service.askQuestion(USER_ID, CONV_ID, "Follow up?");

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<ChatTurn>> historyCaptor = ArgumentCaptor.forClass(List.class);
        verify(ragService).answer(eq(USER_ID), isNull(), eq("Follow up?"), historyCaptor.capture());
        assertThat(historyCaptor.getValue()).containsExactly(
                new ChatTurn(ChatTurn.Role.USER, "First question"),
                new ChatTurn(ChatTurn.Role.ASSISTANT, "Second answer"));
        verify(conversations, never()).advanceUpdatedAtAndTitleIfUnchanged(any(), any(), any(), any());
        assertThat(response.userMessage().createdAt()).isEqualTo(latestTs.plus(1, ChronoUnit.MICROS));
        assertThat(response.assistantMessage().createdAt()).isEqualTo(latestTs.plus(2, ChronoUnit.MICROS));
    }

    @Test
    void ragFailureSavesZeroMessagesAndSkipsWriteTransaction() {
        Conversation conv = conversationWith(CONV_ID, USER_ID, null, "Title", FIXED_NOW);
        when(conversations.findByIdAndUserId(CONV_ID, USER_ID)).thenReturn(Optional.of(conv));
        when(messages.findTop4ByConversationIdOrderByCreatedAtDescIdDesc(CONV_ID)).thenReturn(List.of());

        doThrow(new AiProviderTimeoutException())
                .when(ragService).answer(any(), any(), any(), anyList());
        assertThatThrownBy(() -> service.askQuestion(USER_ID, CONV_ID, "Timeout question?"))
                .isInstanceOf(AiProviderTimeoutException.class);

        doThrow(new AiProviderUnavailableException())
                .when(ragService).answer(any(), any(), any(), anyList());
        assertThatThrownBy(() -> service.askQuestion(USER_ID, CONV_ID, "Down question?"))
                .isInstanceOf(AiProviderUnavailableException.class);

        verify(messages, never()).saveAndFlush(any());
        assertThat(txManager.events).doesNotContain("WRITE_BEGIN");
    }

    @Test
    void concurrentDeleteReturns404AndConcurrentModificationReturns409WithNoSavedMessages() {
        Conversation conv = conversationWith(CONV_ID, USER_ID, null, "Title", FIXED_NOW);
        when(messages.findTop4ByConversationIdOrderByCreatedAtDescIdDesc(CONV_ID)).thenReturn(List.of());
        when(ragService.answer(any(), any(), any(), anyList()))
                .thenReturn(new RagAnswer("Answer [1].", true, List.of(), true, 1, 1, 0));
        when(conversations.advanceUpdatedAtIfUnchanged(CONV_ID, USER_ID, FIXED_NOW)).thenReturn(0);

        // Concurrent modification: conversation still exists.
        when(conversations.findByIdAndUserId(CONV_ID, USER_ID)).thenReturn(Optional.of(conv));
        assertThatThrownBy(() -> service.askQuestion(USER_ID, CONV_ID, "Race question?"))
                .isInstanceOf(ConversationConflictException.class);

        // Concurrent deletion: present in step 1, absent in step 3.
        when(conversations.findByIdAndUserId(CONV_ID, USER_ID))
                .thenReturn(Optional.of(conv))
                .thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.askQuestion(USER_ID, CONV_ID, "Deleted question?"))
                .isInstanceOf(ConversationNotFoundException.class);

        verify(messages, never()).saveAndFlush(any());
    }

    private static Conversation conversationWith(UUID id, UUID userId, UUID docId, String title, Instant ts) {
        Conversation c = Conversation.create(userId, docId, title, ts);
        setField(c, "id", id);
        return c;
    }

    private static Document documentWith(UUID id, UUID userId, String filename, DocumentStatus status, Long profileId) {
        Document doc = Document.newUploaded(userId, filename, UUID.randomUUID() + ".pdf",
                "application/pdf", 123L, "a".repeat(64));
        setField(doc, "id", id);
        setField(doc, "status", status);
        setField(doc, "embeddingProfileId", profileId);
        return doc;
    }

    private static void setField(Object target, String fieldName, Object value) {
        try {
            Field field = target.getClass().getDeclaredField(fieldName);
            field.setAccessible(true);
            field.set(target, value);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static final class RecordingTransactionManager extends AbstractPlatformTransactionManager {

        final List<String> events = new ArrayList<>();

        @Override
        protected Object doGetTransaction() throws TransactionException {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) throws TransactionException {
            events.add(definition.isReadOnly() ? "READ_BEGIN" : "WRITE_BEGIN");
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) throws TransactionException {
            events.add(status.isReadOnly() ? "READ_COMMIT" : "WRITE_COMMIT");
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) throws TransactionException {
            events.add(status.isReadOnly() ? "READ_ROLLBACK" : "WRITE_ROLLBACK");
        }
    }
}
