package com.documind.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.documind.common.exception.InvalidField;
import com.documind.common.exception.ValidationFailedException;
import com.documind.common.web.PageResponse;
import com.documind.document.dto.DocumentDetailResponse;
import com.documind.document.dto.DocumentStatusResponse;
import com.documind.document.dto.DocumentSummaryResponse;
import com.documind.ingestion.DocumentAttemptRepository;
import com.documind.rag.ActiveEmbeddingProfile;
import com.documind.rag.EmbeddingProfile;
import com.documind.rag.EmbeddingProfileRepository;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.test.util.ReflectionTestUtils;

class DocumentServiceTest {

    private static final UUID USER_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID DOC_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final EmbeddingProfile ACTIVE_PROFILE = new EmbeddingProfile(
            1L, "ollama", "nomic-embed-text", "sha256:111111111111aaaa",
            768, "search_document: ", "doc-v1", "search_query: ", "query-v1");
    private static final EmbeddingProfile OLD_PROFILE = new EmbeddingProfile(
            2L, "openai", "text-embedding-3-small", null,
            768, null, "doc-v1", null, "query-v1");

    private DocumentRepository documents;
    private DocumentAttemptRepository attemptRepo;
    private EmbeddingProfileRepository profileRepo;
    private ApplicationEventPublisher eventPublisher;
    private DocumentService service;

    @BeforeEach
    void setUp() {
        documents = mock(DocumentRepository.class);
        attemptRepo = mock(DocumentAttemptRepository.class);
        profileRepo = mock(EmbeddingProfileRepository.class);
        eventPublisher = mock(ApplicationEventPublisher.class);
        service = new DocumentService(
                documents, attemptRepo, profileRepo, new ActiveEmbeddingProfile(ACTIVE_PROFILE), eventPublisher);
    }

    @Test
    void listUsesDefaultsAddsIdTieBreakerAndBatchesNonActiveProfiles() {
        Document current = doc(UUID.randomUUID(), DocumentStatus.COMPLETED, ACTIVE_PROFILE.id());
        Document stale = doc(UUID.randomUUID(), DocumentStatus.COMPLETED, OLD_PROFILE.id());
        Document failed = doc(UUID.randomUUID(), DocumentStatus.FAILED, null);
        when(documents.findByUserId(eq(USER_ID), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(current, stale, failed)));
        when(profileRepo.findAllByIds(List.of(OLD_PROFILE.id())))
                .thenReturn(Map.of(OLD_PROFILE.id(), OLD_PROFILE));

        PageResponse<DocumentSummaryResponse> response = service.list(USER_ID, null, null, null, null);

        ArgumentCaptor<Pageable> captor = ArgumentCaptor.forClass(Pageable.class);
        verify(documents).findByUserId(eq(USER_ID), captor.capture());
        Pageable pageable = captor.getValue();
        assertThat(pageable.getPageNumber()).isZero();
        assertThat(pageable.getPageSize()).isEqualTo(20);
        assertThat(pageable.getSort().toList()).containsExactly(
                Sort.Order.desc("createdAt"),
                Sort.Order.asc("id"));

        verify(profileRepo).findAllByIds(List.of(OLD_PROFILE.id()));
        assertThat(response.content()).hasSize(3);
        assertThat(response.content().get(0).reindexRequired()).isFalse();
        assertThat(response.content().get(0).embeddingModel()).isEqualTo(ACTIVE_PROFILE.label());
        assertThat(response.content().get(1).reindexRequired()).isTrue();
        assertThat(response.content().get(1).embeddingModel()).isEqualTo(OLD_PROFILE.label());
        assertThat(response.content().get(2).reindexRequired()).isFalse();
        assertThat(response.content().get(2).embeddingModel()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "createdAt,asc",
            "updatedAt,desc",
            "originalFilename",
            "sizeBytes,DESC",
            "status,ASC"
    })
    void acceptsAllWhitelistedSortOptionsWithIdTieBreaker(String sortParam) {
        DocumentService.ListQuery query = DocumentService.parseListQuery("1", "100", "COMPLETED", sortParam);
        assertThat(query.page()).isEqualTo(1);
        assertThat(query.size()).isEqualTo(100);
        assertThat(query.status()).isEqualTo(DocumentStatus.COMPLETED);
        assertThat(query.sort().getOrderFor("id")).isEqualTo(Sort.Order.asc("id"));
    }

    @Test
    void rejectsInvalidListParametersAndReportsAllFieldErrors() {
        assertThatThrownBy(() -> DocumentService.parseListQuery("-1", "101", "UNKNOWN", "storageKey,sideways"))
                .isInstanceOf(ValidationFailedException.class)
                .satisfies(ex -> {
                    ValidationFailedException vfe = (ValidationFailedException) ex;
                    assertThat(vfe.fieldErrors()).extracting(InvalidField::field)
                            .containsExactlyInAnyOrder("page", "size", "status", "sort");
                });

        assertThatThrownBy(() -> DocumentService.parseListQuery("abc", "0", " ", "createdAt,asc,extra"))
                .isInstanceOf(ValidationFailedException.class)
                .satisfies(ex -> {
                    ValidationFailedException vfe = (ValidationFailedException) ex;
                    assertThat(vfe.fieldErrors()).extracting(InvalidField::field)
                            .containsExactlyInAnyOrder("page", "size", "status", "sort");
                });

        assertThatThrownBy(() -> DocumentService.parseListQuery("0", "10", null, "createdAt,sideways"))
                .isInstanceOf(ValidationFailedException.class)
                .satisfies(ex -> {
                    ValidationFailedException vfe = (ValidationFailedException) ex;
                    assertThat(vfe.fieldErrors()).extracting(InvalidField::field).containsExactly("sort");
                });
    }

    @Test
    void getDetailCalculatesReindexRequiredAndNeverExposesStorageKey() {
        Document stale = doc(DOC_ID, DocumentStatus.COMPLETED, OLD_PROFILE.id());
        when(documents.findByIdAndUserId(DOC_ID, USER_ID)).thenReturn(Optional.of(stale));
        when(profileRepo.findById(OLD_PROFILE.id())).thenReturn(Optional.of(OLD_PROFILE));

        DocumentDetailResponse detail = service.getDetail(USER_ID, DOC_ID);
        assertThat(detail.reindexRequired()).isTrue();
        assertThat(detail.embeddingModel()).isEqualTo(OLD_PROFILE.label());
        assertThat(detail.id()).isEqualTo(DOC_ID);

        when(documents.findByIdAndUserId(DOC_ID, USER_ID)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.getDetail(USER_ID, DOC_ID))
                .isInstanceOf(DocumentNotFoundException.class);
    }

    @Test
    void reprocessPublishesEventOnSuccessAndMapsRejectionReasons() {
        Instant now = Instant.parse("2026-12-24T12:00:00Z");
        when(attemptRepo.requeueForReprocess(DOC_ID, USER_ID, ACTIVE_PROFILE.id()))
                .thenReturn(Optional.of(new DocumentStatusView(DOC_ID, DocumentStatus.UPLOADED, null, now)));

        DocumentStatusResponse response = service.reprocess(USER_ID, DOC_ID, "trace-reproc");
        assertThat(response.status()).isEqualTo(DocumentStatus.UPLOADED);
        assertThat(response.failureReason()).isNull();
        verify(eventPublisher).publishEvent(new DocumentReprocessedEvent(DOC_ID, USER_ID, "trace-reproc"));

        when(attemptRepo.requeueForReprocess(DOC_ID, USER_ID, ACTIVE_PROFILE.id())).thenReturn(Optional.empty());
        when(documents.findStatusViewByIdAndUserId(DOC_ID, USER_ID))
                .thenReturn(Optional.of(new DocumentStatusView(DOC_ID, DocumentStatus.PROCESSING, null, now)));
        assertThatThrownBy(() -> service.reprocess(USER_ID, DOC_ID, "trace-busy"))
                .isInstanceOf(InvalidDocumentStateException.class);

        when(documents.findStatusViewByIdAndUserId(DOC_ID, USER_ID))
                .thenReturn(Optional.of(new DocumentStatusView(DOC_ID, DocumentStatus.UPLOADED, null, now)));
        assertThatThrownBy(() -> service.reprocess(USER_ID, DOC_ID, "trace-up"))
                .isInstanceOf(InvalidDocumentStateException.class);

        when(documents.findStatusViewByIdAndUserId(DOC_ID, USER_ID))
                .thenReturn(Optional.of(new DocumentStatusView(DOC_ID, DocumentStatus.COMPLETED, null, now)));
        assertThatThrownBy(() -> service.reprocess(USER_ID, DOC_ID, "trace-done"))
                .isInstanceOf(InvalidDocumentStateException.class);

        when(documents.findStatusViewByIdAndUserId(DOC_ID, USER_ID)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.reprocess(USER_ID, DOC_ID, "trace-404"))
                .isInstanceOf(DocumentNotFoundException.class);
    }

    @Test
    void deletePublishesEventOrThrowsBusyOrNotFound() {
        when(attemptRepo.deleteIfNotProcessing(DOC_ID, USER_ID)).thenReturn(Optional.of("abc.pdf"));
        service.delete(USER_ID, DOC_ID, "trace-del");
        verify(eventPublisher).publishEvent(new DocumentDeletedEvent(DOC_ID, USER_ID, "abc.pdf", "trace-del"));

        when(attemptRepo.deleteIfNotProcessing(DOC_ID, USER_ID)).thenReturn(Optional.empty());
        when(documents.existsByIdAndUserId(DOC_ID, USER_ID)).thenReturn(true);
        assertThatThrownBy(() -> service.delete(USER_ID, DOC_ID, "trace-busy"))
                .isInstanceOf(DocumentBusyException.class);

        when(documents.existsByIdAndUserId(DOC_ID, USER_ID)).thenReturn(false);
        assertThatThrownBy(() -> service.delete(USER_ID, DOC_ID, "trace-missing"))
                .isInstanceOf(DocumentNotFoundException.class);

        verify(eventPublisher, never()).publishEvent(new DocumentDeletedEvent(DOC_ID, USER_ID, "abc.pdf", "trace-busy"));
        verifyNoInteractions(profileRepo);
    }

    private static Document doc(UUID id, DocumentStatus status, Long profileId) {
        Document d = Document.newUploaded(USER_ID, "sample.pdf", id + ".pdf", "application/pdf", 123L, "a".repeat(64));
        ReflectionTestUtils.setField(d, "id", id);
        ReflectionTestUtils.setField(d, "status", status);
        ReflectionTestUtils.setField(d, "embeddingProfileId", profileId);
        return d;
    }
}
