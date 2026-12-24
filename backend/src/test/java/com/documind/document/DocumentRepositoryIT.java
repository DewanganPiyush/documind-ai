package com.documind.document;

import static com.documind.support.TestData.uniqueEmail;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.documind.common.persistence.DatabaseConstraints;
import com.documind.support.AbstractIntegrationTest;
import com.documind.user.Role;
import com.documind.user.User;
import com.documind.user.UserRepository;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;

/** {@link Document} 21-column mapping and {@link DocumentRepository} queries against the real V1 schema. */
class DocumentRepositoryIT extends AbstractIntegrationTest {

    private static final String HASH = "$2a$10$abcdefghijklmnopqrstuuJ8tSxk0X1P0.mm4M8m2Wn8Vd3w2bF1e";

    @Autowired
    DocumentRepository documents;

    @Autowired
    UserRepository users;

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void newUploadedDocumentPersistsAllColumnsAndDefaults() {
        User owner = saveUser();
        String storageKey = UUID.randomUUID() + ".pdf";
        String contentHash = sha256Hex('a');

        Document saved = documents.saveAndFlush(Document.newUploaded(
                owner.getId(), "employee-policy.pdf", storageKey, "application/pdf", 12345L, contentHash));

        assertThat(saved.getId()).isNotNull();
        assertThat(saved.getUserId()).isEqualTo(owner.getId());
        assertThat(saved.getOriginalFilename()).isEqualTo("employee-policy.pdf");
        assertThat(saved.getStorageKey()).isEqualTo(storageKey);
        assertThat(saved.getContentType()).isEqualTo("application/pdf");
        assertThat(saved.getSizeBytes()).isEqualTo(12345L);
        assertThat(saved.getContentHash()).isEqualTo(contentHash);
        assertThat(saved.getStatus()).isEqualTo(DocumentStatus.UPLOADED);
        assertThat(saved.getProcessingAttemptCount()).isZero();
        assertThat(saved.getPageCount()).isNull();
        assertThat(saved.getChunkCount()).isNull();
        assertThat(saved.getEmbeddingProfileId()).isNull();
        assertThat(saved.getFailureReason()).isNull();
        assertThat(saved.getProcessingAttemptId()).isNull();
        assertThat(saved.getProcessingWorker()).isNull();
        assertThat(saved.getLeaseExpiresAt()).isNull();
        assertThat(saved.getHeartbeatAt()).isNull();
        assertThat(saved.getProcessingStartedAt()).isNull();
        assertThat(saved.getProcessingCompletedAt()).isNull();
        assertThat(saved.getCreatedAt()).isNotNull();
        assertThat(saved.getUpdatedAt()).isNotNull();

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT status, content_hash, content_type, size_bytes, processing_attempt_count FROM documents WHERE id = ?",
                saved.getId());
        assertThat(row)
                .containsEntry("status", "UPLOADED")
                .containsEntry("content_hash", contentHash)
                .containsEntry("content_type", "application/pdf")
                .containsEntry("size_bytes", 12345L)
                .containsEntry("processing_attempt_count", 0);
    }

    @Test
    void ownershipQueriesIsolateUsers() {
        User userA = saveUser();
        User userB = saveUser();
        Document docA = saveUploaded(userA.getId(), "a.pdf", sha256Hex('b'));

        assertThat(documents.findByIdAndUserId(docA.getId(), userA.getId())).isPresent();
        assertThat(documents.findByIdAndUserId(docA.getId(), userB.getId())).isEmpty();
        assertThat(documents.existsByIdAndUserId(docA.getId(), userA.getId())).isTrue();
        assertThat(documents.existsByIdAndUserId(docA.getId(), userB.getId())).isFalse();
        assertThat(documents.findStatusViewByIdAndUserId(docA.getId(), userA.getId()))
                .get()
                .satisfies(view -> {
                    assertThat(view.id()).isEqualTo(docA.getId());
                    assertThat(view.status()).isEqualTo(DocumentStatus.UPLOADED);
                    assertThat(view.failureReason()).isNull();
                    assertThat(view.updatedAt()).isNotNull();
                });
        assertThat(documents.findStatusViewByIdAndUserId(docA.getId(), userB.getId())).isEmpty();
    }

    @Test
    void duplicateHashIsBlockedPerUserButAllowedAcrossUsers() {
        User userA = saveUser();
        User userB = saveUser();
        String hash = sha256Hex('c');
        saveUploaded(userA.getId(), "first.pdf", hash);

        assertThat(documents.findByUserIdAndContentHash(userA.getId(), hash)).isPresent();
        assertThat(documents.findByUserIdAndContentHash(userB.getId(), hash)).isEmpty();

        assertThatThrownBy(() -> documents.saveAndFlush(Document.newUploaded(
                userA.getId(), "dup.pdf", UUID.randomUUID() + ".pdf", "application/pdf", 500L, hash)))
                .isInstanceOf(DataIntegrityViolationException.class)
                .satisfies(ex -> assertThat(DatabaseConstraints.isViolationOf(
                        (DataIntegrityViolationException) ex, "uk_documents_user_hash")).isTrue());

        Document userBDoc = saveUploaded(userB.getId(), "same-content.pdf", hash);
        assertThat(userBDoc.getId()).isNotNull();
    }

    @Test
    void listingSupportsPaginationSortingAndStatusFilter() {
        User owner = saveUser();
        Document first = saveUploaded(owner.getId(), "one.pdf", sha256Hex('1'));
        Document second = saveUploaded(owner.getId(), "two.pdf", sha256Hex('2'));
        jdbc.update("UPDATE documents SET status = 'FAILED', failure_reason = 'No extractable text' WHERE id = ?",
                first.getId());

        Page<Document> all = documents.findByUserId(owner.getId(),
                PageRequest.of(0, 10, Sort.by(Sort.Direction.ASC, "originalFilename")));
        assertThat(all.getContent()).extracting(Document::getId).containsExactly(first.getId(), second.getId());

        Page<Document> failed = documents.findByUserIdAndStatus(owner.getId(), DocumentStatus.FAILED,
                PageRequest.of(0, 10));
        assertThat(failed.getContent()).extracting(Document::getId).containsExactly(first.getId());
    }

    @Test
    void databaseEnforcesProcessingLeaseAndCompletedProfileConstraints() {
        User owner = saveUser();
        Document doc = saveUploaded(owner.getId(), "constraints.pdf", sha256Hex('d'));

        assertThatThrownBy(() -> jdbc.update("UPDATE documents SET status = 'PROCESSING' WHERE id = ?", doc.getId()))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE documents SET status = 'COMPLETED' WHERE id = ?", doc.getId()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void toStringOmitsSensitiveOrUserProvidedFields() {
        String storageKey = UUID.randomUUID() + ".pdf";
        String hash = sha256Hex('e');
        Document doc = Document.newUploaded(UUID.randomUUID(), "confidential-salary.pdf", storageKey,
                "application/pdf", 999L, hash);

        assertThat(doc.toString()).doesNotContain("confidential-salary.pdf", storageKey, hash);
    }

    private User saveUser() {
        return users.saveAndFlush(User.newUser(uniqueEmail(), HASH, "Doc User", Role.USER));
    }

    private Document saveUploaded(UUID userId, String filename, String contentHash) {
        return documents.saveAndFlush(Document.newUploaded(
                userId, filename, UUID.randomUUID() + ".pdf", "application/pdf", 1024L, contentHash));
    }

    private static String sha256Hex(char ch) {
        return String.valueOf(ch).repeat(64);
    }
}
