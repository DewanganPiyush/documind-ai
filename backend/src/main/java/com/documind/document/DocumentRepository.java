package com.documind.document;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Ownership-scoped queries for {@link Document}. Every lookup takes {@code userId} so callers cannot access
 * another user's document by ID alone (docs/architecture.md, §2.5).
 */
public interface DocumentRepository extends JpaRepository<Document, UUID> {

    Optional<Document> findByIdAndUserId(UUID id, UUID userId);

    boolean existsByIdAndUserId(UUID id, UUID userId);

    Optional<Document> findByUserIdAndContentHash(UUID userId, String contentHash);

    /**
     * Internal lookup by server-generated UUID storage key, used only by {@link UploadOutcomeVerifier} to
     * confirm an ambiguous upload commit. Never expose or call directly from user-facing endpoints.
     */
    Optional<Document> findByStorageKey(String storageKey);

    Page<Document> findByUserId(UUID userId, Pageable pageable);

    Page<Document> findByUserIdAndStatus(UUID userId, DocumentStatus status, Pageable pageable);

    @Query("""
            SELECT new com.documind.document.DocumentStatusView(d.id, d.status, d.failureReason, d.updatedAt)
            FROM Document d
            WHERE d.id = :id AND d.userId = :userId
            """)
    Optional<DocumentStatusView> findStatusViewByIdAndUserId(@Param("id") UUID id, @Param("userId") UUID userId);

    @Query("""
            SELECT new com.documind.document.DocumentNameView(d.id, d.originalFilename)
            FROM Document d
            WHERE d.userId = :userId AND d.id IN :ids
            """)
    List<DocumentNameView> findNamesByUserIdAndIdIn(@Param("userId") UUID userId, @Param("ids") Collection<UUID> ids);

    @Query("""
            SELECT new com.documind.document.DocumentStatusCount(d.status, COUNT(d))
            FROM Document d
            WHERE d.userId = :userId
            GROUP BY d.status
            """)
    List<DocumentStatusCount> countByStatusForUser(@Param("userId") UUID userId);
}
