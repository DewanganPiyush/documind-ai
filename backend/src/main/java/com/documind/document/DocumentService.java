package com.documind.document;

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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Ownership-scoped lifecycle operations for documents: listing, details, status polling, reprocessing, and
 * deletion (docs/api-documentation.md, §6.2; docs/architecture.md, §3.3 and §3.6).
 */
@Service
public class DocumentService {

    static final int DEFAULT_PAGE = 0;
    static final int DEFAULT_SIZE = 20;
    static final int MAX_SIZE = 100;
    static final String DEFAULT_SORT = "createdAt,desc";
    static final Set<String> ALLOWED_SORT_FIELDS = Set.of(
            "createdAt", "updatedAt", "originalFilename", "sizeBytes", "status");

    private static final Logger log = LoggerFactory.getLogger(DocumentService.class);

    private final DocumentRepository documents;
    private final DocumentAttemptRepository attemptRepository;
    private final EmbeddingProfileRepository embeddingProfileRepository;
    private final ActiveEmbeddingProfile activeProfile;
    private final ApplicationEventPublisher eventPublisher;

    public DocumentService(
            DocumentRepository documents,
            DocumentAttemptRepository attemptRepository,
            EmbeddingProfileRepository embeddingProfileRepository,
            ActiveEmbeddingProfile activeProfile,
            ApplicationEventPublisher eventPublisher) {
        this.documents = Objects.requireNonNull(documents, "documents must not be null");
        this.attemptRepository = Objects.requireNonNull(attemptRepository, "attemptRepository must not be null");
        this.embeddingProfileRepository = Objects.requireNonNull(
                embeddingProfileRepository, "embeddingProfileRepository must not be null");
        this.activeProfile = Objects.requireNonNull(activeProfile, "activeProfile must not be null");
        this.eventPublisher = Objects.requireNonNull(eventPublisher, "eventPublisher must not be null");
    }

    @Transactional(readOnly = true)
    public PageResponse<DocumentSummaryResponse> list(
            UUID userId, String rawPage, String rawSize, String rawStatus, String rawSort) {
        Objects.requireNonNull(userId, "userId must not be null");
        ListQuery query = parseListQuery(rawPage, rawSize, rawStatus, rawSort);
        Pageable pageable = PageRequest.of(query.page(), query.size(), query.sort());

        Page<Document> page = query.status() == null
                ? documents.findByUserId(userId, pageable)
                : documents.findByUserIdAndStatus(userId, query.status(), pageable);

        List<Long> nonActiveProfileIds = page.getContent().stream()
                .map(Document::getEmbeddingProfileId)
                .filter(id -> id != null && !Objects.equals(id, activeProfile.id()))
                .distinct()
                .toList();
        Map<Long, EmbeddingProfile> resolvedProfiles = nonActiveProfileIds.isEmpty()
                ? Map.of()
                : embeddingProfileRepository.findAllByIds(nonActiveProfileIds);

        Page<DocumentSummaryResponse> mapped = page.map(doc ->
                DocumentSummaryResponse.from(
                        doc,
                        resolveProfileLabel(doc.getEmbeddingProfileId(), resolvedProfiles),
                        isReindexRequired(doc)));
        return PageResponse.from(mapped);
    }

    @Transactional(readOnly = true)
    public DocumentDetailResponse getDetail(UUID userId, UUID documentId) {
        Objects.requireNonNull(userId, "userId must not be null");
        Objects.requireNonNull(documentId, "documentId must not be null");
        Document doc = documents.findByIdAndUserId(documentId, userId)
                .orElseThrow(DocumentNotFoundException::new);

        String embeddingModel = resolveSingleProfileLabel(doc.getEmbeddingProfileId());
        return DocumentDetailResponse.from(doc, embeddingModel, isReindexRequired(doc));
    }

    @Transactional(readOnly = true)
    public DocumentStatusResponse getStatus(UUID userId, UUID documentId) {
        Objects.requireNonNull(userId, "userId must not be null");
        Objects.requireNonNull(documentId, "documentId must not be null");
        DocumentStatusView view = documents.findStatusViewByIdAndUserId(documentId, userId)
                .orElseThrow(DocumentNotFoundException::new);
        return DocumentStatusResponse.from(view);
    }

    @Transactional
    public DocumentStatusResponse reprocess(UUID userId, UUID documentId, String traceId) {
        Objects.requireNonNull(userId, "userId must not be null");
        Objects.requireNonNull(documentId, "documentId must not be null");

        Optional<DocumentStatusView> updated = attemptRepository.requeueForReprocess(
                documentId, userId, activeProfile.id());
        if (updated.isEmpty()) {
            DocumentStatusView existing = documents.findStatusViewByIdAndUserId(documentId, userId)
                    .orElseThrow(DocumentNotFoundException::new);
            throw new InvalidDocumentStateException(reprocessRejectedMessage(existing.status()));
        }

        eventPublisher.publishEvent(new DocumentReprocessedEvent(documentId, userId, traceId));
        log.info("Queued document {} for reprocessing (user={})", documentId, userId);
        return DocumentStatusResponse.from(updated.get());
    }

    @Transactional
    public void delete(UUID userId, UUID documentId, String traceId) {
        Objects.requireNonNull(userId, "userId must not be null");
        Objects.requireNonNull(documentId, "documentId must not be null");

        Optional<String> deletedStorageKey = attemptRepository.deleteIfNotProcessing(documentId, userId);
        if (deletedStorageKey.isEmpty()) {
            if (documents.existsByIdAndUserId(documentId, userId)) {
                throw new DocumentBusyException();
            }
            throw new DocumentNotFoundException();
        }

        eventPublisher.publishEvent(new DocumentDeletedEvent(documentId, userId, deletedStorageKey.get(), traceId));
        log.info("Deleted document {} (user={}); physical file scheduled for post-commit removal",
                documentId, userId);
    }

    private boolean isReindexRequired(Document doc) {
        return doc.getStatus() == DocumentStatus.COMPLETED
                && !Objects.equals(doc.getEmbeddingProfileId(), activeProfile.id());
    }

    private String resolveProfileLabel(Long profileId, Map<Long, EmbeddingProfile> otherProfiles) {
        if (profileId == null) {
            return null;
        }
        if (Objects.equals(profileId, activeProfile.id())) {
            return activeProfile.profile().label();
        }
        EmbeddingProfile profile = otherProfiles.get(profileId);
        return profile == null ? null : profile.label();
    }

    private String resolveSingleProfileLabel(Long profileId) {
        if (profileId == null) {
            return null;
        }
        if (Objects.equals(profileId, activeProfile.id())) {
            return activeProfile.profile().label();
        }
        return embeddingProfileRepository.findById(profileId)
                .map(EmbeddingProfile::label)
                .orElse(null);
    }

    private static String reprocessRejectedMessage(DocumentStatus status) {
        return switch (status) {
            case PROCESSING -> "Document is currently being processed and cannot be reprocessed";
            case UPLOADED -> "Document is already queued for processing";
            case COMPLETED -> "Document is already indexed with the active embedding profile";
            case FAILED -> "Document cannot be reprocessed in its current state";
        };
    }

    static ListQuery parseListQuery(String rawPage, String rawSize, String rawStatus, String rawSort) {
        List<InvalidField> errors = new ArrayList<>();

        int page = DEFAULT_PAGE;
        if (rawPage != null) {
            try {
                page = Integer.parseInt(rawPage);
                if (page < 0) {
                    errors.add(new InvalidField("page", "must be greater than or equal to 0"));
                }
            } catch (NumberFormatException ex) {
                errors.add(new InvalidField("page", "must be a valid integer"));
            }
        }

        int size = DEFAULT_SIZE;
        if (rawSize != null) {
            try {
                size = Integer.parseInt(rawSize);
                if (size < 1 || size > MAX_SIZE) {
                    errors.add(new InvalidField("size", "must be between 1 and " + MAX_SIZE));
                }
            } catch (NumberFormatException ex) {
                errors.add(new InvalidField("size", "must be a valid integer"));
            }
        }

        DocumentStatus status = null;
        if (rawStatus != null) {
            try {
                status = DocumentStatus.valueOf(rawStatus);
            } catch (IllegalArgumentException ex) {
                errors.add(new InvalidField("status",
                        "must be one of UPLOADED, PROCESSING, COMPLETED, FAILED"));
            }
        }

        Sort sort = parseSort(rawSort == null ? DEFAULT_SORT : rawSort, errors);

        if (!errors.isEmpty()) {
            throw new ValidationFailedException(errors);
        }
        return new ListQuery(page, size, status, sort);
    }

    private static Sort parseSort(String rawSort, List<InvalidField> errors) {
        String[] parts = rawSort.split(",", -1);
        if (parts.length < 1 || parts.length > 2) {
            errors.add(new InvalidField("sort", "must be in the format 'field' or 'field,asc|desc'"));
            return Sort.unsorted();
        }
        String field = parts[0];
        if (!ALLOWED_SORT_FIELDS.contains(field)) {
            errors.add(new InvalidField("sort",
                    "sort field must be one of: createdAt, updatedAt, originalFilename, sizeBytes, status"));
            return Sort.unsorted();
        }
        Sort.Direction direction = Sort.Direction.ASC;
        if (parts.length == 2) {
            if ("asc".equalsIgnoreCase(parts[1])) {
                direction = Sort.Direction.ASC;
            } else if ("desc".equalsIgnoreCase(parts[1])) {
                direction = Sort.Direction.DESC;
            } else {
                errors.add(new InvalidField("sort", "sort direction must be 'asc' or 'desc'"));
                return Sort.unsorted();
            }
        }
        return Sort.by(new Sort.Order(direction, field), Sort.Order.asc("id"));
    }

    record ListQuery(int page, int size, DocumentStatus status, Sort sort) {
    }
}
