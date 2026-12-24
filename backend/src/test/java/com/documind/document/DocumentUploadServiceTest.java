package com.documind.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.documind.document.UploadOutcomeVerifier.Absent;
import com.documind.document.UploadOutcomeVerifier.Committed;
import com.documind.document.UploadOutcomeVerifier.Unknown;
import com.documind.document.dto.DocumentUploadResponse;
import com.documind.document.storage.FileStorageService;
import com.documind.document.storage.StagedUpload;
import com.documind.document.storage.StorageException;
import com.documind.ingestion.DocumentProcessingDispatcher;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.util.unit.DataSize;

class DocumentUploadServiceTest {

    private static final UUID USER_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID DOC_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final String HASH = "a".repeat(64);
    private static final String STAGING_ID = "33333333-3333-3333-3333-333333333333.part";
    private static final String STORAGE_KEY = "44444444-4444-4444-4444-444444444444.pdf";

    private FileStorageService fileStorage;
    private DocumentRepository documents;
    private JdbcTemplate jdbc;
    private PlatformTransactionManager txManager;
    private ApplicationEventPublisher eventPublisher;
    private UploadOutcomeVerifier verifier;
    private DocumentProcessingDispatcher dispatcher;
    private DocumentUploadService service;

    @BeforeEach
    void setUp() {
        UploadProperties uploadProps = new UploadProperties(DataSize.ofMegabytes(20), 500);
        fileStorage = mock(FileStorageService.class);
        documents = mock(DocumentRepository.class);
        jdbc = mock(JdbcTemplate.class);
        txManager = mock(PlatformTransactionManager.class);
        eventPublisher = mock(ApplicationEventPublisher.class);
        verifier = mock(UploadOutcomeVerifier.class);
        dispatcher = mock(DocumentProcessingDispatcher.class);

        when(txManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(jdbc.queryForObject(anyString(), any(RowMapper.class)))
                .thenReturn(new PgSessionIdentity(42, OffsetDateTime.now()));

        service = new DocumentUploadService(new UploadValidator(uploadProps), uploadProps, fileStorage,
                documents, jdbc, txManager, eventPublisher, verifier, dispatcher);
    }

    @Test
    void happyPathStagesPromotesPersistsAndPublishesEvent() {
        StagedUpload staged = new StagedUpload(STAGING_ID, 128, HASH);
        Document saved = mockDocument(DOC_ID);
        org.mockito.Mockito.doReturn(staged).when(fileStorage).stagePdf(any(), anyLong());
        when(documents.findByUserIdAndContentHash(USER_ID, HASH)).thenReturn(Optional.empty());
        when(fileStorage.promote(staged)).thenReturn(STORAGE_KEY);
        when(documents.saveAndFlush(any(Document.class))).thenReturn(saved);

        DocumentUploadResponse response = service.upload(USER_ID, validFile(), "trace-1");

        assertThat(response.id()).isEqualTo(DOC_ID);
        assertThat(response.status()).isEqualTo(DocumentStatus.UPLOADED);
        verify(eventPublisher).publishEvent(new DocumentUploadedEvent(DOC_ID, USER_ID, "trace-1"));
        verifyNoInteractions(verifier);
        verifyNoInteractions(dispatcher);
    }

    @Test
    void duplicatePreCheckDiscardsStagedFileWithoutPromoting() {
        StagedUpload staged = new StagedUpload(STAGING_ID, 128, HASH);
        Document existing = mockDocument(DOC_ID);
        when(fileStorage.stagePdf(any(), anyLong())).thenReturn(staged);
        when(documents.findByUserIdAndContentHash(USER_ID, HASH)).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> service.upload(USER_ID, validFile(), "trace-1"))
                .isInstanceOf(DuplicateDocumentException.class)
                .extracting("existingDocumentId").isEqualTo(DOC_ID);

        verify(fileStorage).discardStaged(staged);
        verify(fileStorage, never()).promote(any());
        verifyNoInteractions(verifier);
    }

    @Test
    void storageFailureDuringStageOrPromoteReturnsUploadFailedWithoutDbInsert() {
        StagedUpload staged = new StagedUpload(STAGING_ID, 128, HASH);
        when(fileStorage.stagePdf(any(), anyLong())).thenThrow(new StorageException("disk full", new IOException()));

        assertThatThrownBy(() -> service.upload(USER_ID, validFile(), "trace-1"))
                .isInstanceOf(UploadFailedException.class);
        verify(documents, never()).saveAndFlush(any());

        org.mockito.Mockito.doReturn(staged).when(fileStorage).stagePdf(any(), anyLong());
        when(documents.findByUserIdAndContentHash(USER_ID, HASH)).thenReturn(Optional.empty());
        when(fileStorage.promote(staged)).thenThrow(new StorageException("move failed", new IOException()));

        assertThatThrownBy(() -> service.upload(USER_ID, validFile(), "trace-1"))
                .isInstanceOf(UploadFailedException.class);
        verify(documents, never()).saveAndFlush(any());
    }

    @Test
    void definiteFailureDeletesPromotedFileWithoutCallingVerifier() {
        StagedUpload staged = new StagedUpload(STAGING_ID, 128, HASH);
        org.mockito.Mockito.doReturn(staged).when(fileStorage).stagePdf(any(), anyLong());
        when(documents.findByUserIdAndContentHash(USER_ID, HASH)).thenReturn(Optional.empty());
        when(fileStorage.promote(staged)).thenReturn(STORAGE_KEY);
        when(documents.saveAndFlush(any(Document.class))).thenThrow(new IllegalStateException("db error"));

        assertThatThrownBy(() -> service.upload(USER_ID, validFile(), "trace-1"))
                .isInstanceOf(UploadFailedException.class);

        verify(fileStorage).deleteIfExists(STORAGE_KEY);
        verifyNoInteractions(verifier);
    }

    @Test
    void definiteDuplicateConstraintViolationDeletesFileAndThrowsConflict() {
        StagedUpload staged = new StagedUpload(STAGING_ID, 128, HASH);
        Document existing = mockDocument(DOC_ID);
        ConstraintViolationException cve = new ConstraintViolationException(
                "dup", new SQLException("duplicate key", "23505"), "uk_documents_user_hash");
        when(fileStorage.stagePdf(any(), anyLong())).thenReturn(staged);
        when(documents.findByUserIdAndContentHash(USER_ID, HASH))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(existing));
        when(fileStorage.promote(staged)).thenReturn(STORAGE_KEY);
        when(documents.saveAndFlush(any(Document.class)))
                .thenThrow(new DataIntegrityViolationException("dup", cve));

        assertThatThrownBy(() -> service.upload(USER_ID, validFile(), "trace-1"))
                .isInstanceOf(DuplicateDocumentException.class)
                .extracting("existingDocumentId").isEqualTo(DOC_ID);

        verify(fileStorage).deleteIfExists(STORAGE_KEY);
        verifyNoInteractions(verifier);
    }

    @Test
    void ambiguousCommitOutcomesHandleCommittedAbsentAndUnknown() {
        StagedUpload staged = new StagedUpload(STAGING_ID, 128, HASH);
        Document saved = mockDocument(DOC_ID);
        org.mockito.Mockito.doReturn(staged).when(fileStorage).stagePdf(any(), anyLong());
        when(documents.findByUserIdAndContentHash(USER_ID, HASH)).thenReturn(Optional.empty());
        when(fileStorage.promote(staged)).thenReturn(STORAGE_KEY);
        when(documents.saveAndFlush(any(Document.class))).thenReturn(saved);
        org.mockito.Mockito.doThrow(new TransactionSystemException("lost ack"))
                .when(txManager).commit(any(TransactionStatus.class));

        when(verifier.verify(anyString(), any())).thenReturn(new Committed(saved));
        assertThat(service.upload(USER_ID, validFile(), "trace-1").id()).isEqualTo(DOC_ID);
        verify(fileStorage, never()).deleteIfExists(STORAGE_KEY);
        verify(dispatcher).submit(DOC_ID, "trace-1");

        when(verifier.verify(anyString(), any())).thenReturn(new Absent());
        assertThatThrownBy(() -> service.upload(USER_ID, validFile(), "trace-1"))
                .isInstanceOf(UploadFailedException.class);
        verify(fileStorage).deleteIfExists(STORAGE_KEY);
        verify(dispatcher, times(1)).submit(any(), anyString());

        when(verifier.verify(anyString(), any())).thenReturn(new Unknown());
        assertThatThrownBy(() -> service.upload(USER_ID, validFile(), "trace-1"))
                .isInstanceOf(UploadOutcomeUnknownException.class);
        verify(dispatcher, times(1)).submit(any(), anyString());
    }

    private static MockMultipartFile validFile() {
        return new MockMultipartFile("file", "policy.pdf", "application/pdf",
                "%PDF-1.7\ncontent".getBytes(StandardCharsets.US_ASCII));
    }

    private static Document mockDocument(UUID id) {
        Document doc = mock(Document.class);
        when(doc.getId()).thenReturn(id);
        when(doc.getOriginalFilename()).thenReturn("policy.pdf");
        when(doc.getSizeBytes()).thenReturn(128L);
        when(doc.getStatus()).thenReturn(DocumentStatus.UPLOADED);
        return doc;
    }
}
