package com.documind.document;

import com.documind.auth.AuthenticatedUser;
import com.documind.common.exception.ApiException;
import com.documind.common.exception.ErrorCode;
import com.documind.common.web.PageResponse;
import com.documind.common.web.TraceIdFilter;
import com.documind.document.dto.DocumentDetailResponse;
import com.documind.document.dto.DocumentStatusResponse;
import com.documind.document.dto.DocumentSummaryResponse;
import com.documind.document.dto.DocumentUploadResponse;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * REST endpoints for document upload, listing, details, status polling, reprocessing, and deletion
 * (docs/api-documentation.md, §6.2).
 *
 * <p>The owner is always resolved from {@link AuthenticatedUser}; no {@code userId} parameter is accepted,
 * and neither storage keys nor physical filesystem paths are returned.
 */
@RestController
@RequestMapping("/api/v1/documents")
public class DocumentController {

    private final DocumentUploadService uploadService;
    private final DocumentService documentService;

    public DocumentController(DocumentUploadService uploadService, DocumentService documentService) {
        this.uploadService = uploadService;
        this.documentService = documentService;
    }

    /** {@code 202 Accepted} with {@code Location} and {@link DocumentUploadResponse}. */
    @PostMapping(path = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<DocumentUploadResponse> upload(
            @AuthenticationPrincipal AuthenticatedUser me,
            @RequestPart(value = "file", required = false) MultipartFile file,
            HttpServletRequest request) {
        UUID userId = requireUserId(me);
        DocumentUploadResponse response = uploadService.upload(userId, file, TraceIdFilter.traceIdOf(request));
        return ResponseEntity.accepted()
                .location(URI.create("/api/v1/documents/" + response.id()))
                .body(response);
    }

    /** {@code 200 OK} with paged {@link DocumentSummaryResponse} rows for the authenticated user. */
    @GetMapping
    public PageResponse<DocumentSummaryResponse> list(
            @AuthenticationPrincipal AuthenticatedUser me,
            @RequestParam(required = false) String page,
            @RequestParam(required = false) String size,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String sort) {
        return documentService.list(requireUserId(me), page, size, status, sort);
    }

    /** {@code 200 OK} with full metadata for a single user-owned document. */
    @GetMapping("/{id}")
    public DocumentDetailResponse getDetail(
            @AuthenticationPrincipal AuthenticatedUser me,
            @PathVariable UUID id) {
        return documentService.getDetail(requireUserId(me), id);
    }

    /** {@code 200 OK} with lightweight status fields for polling. */
    @GetMapping("/{id}/status")
    public DocumentStatusResponse getStatus(
            @AuthenticationPrincipal AuthenticatedUser me,
            @PathVariable UUID id) {
        return documentService.getStatus(requireUserId(me), id);
    }

    /** {@code 202 Accepted} with {@link DocumentStatusResponse} reset to {@code UPLOADED}. */
    @PostMapping("/{id}/reprocess")
    public ResponseEntity<DocumentStatusResponse> reprocess(
            @AuthenticationPrincipal AuthenticatedUser me,
            @PathVariable UUID id,
            HttpServletRequest request) {
        DocumentStatusResponse response = documentService.reprocess(
                requireUserId(me), id, TraceIdFilter.traceIdOf(request));
        return ResponseEntity.accepted().body(response);
    }

    /** {@code 204 No Content} after database deletion commits; physical file removal runs asynchronously. */
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(
            @AuthenticationPrincipal AuthenticatedUser me,
            @PathVariable UUID id,
            HttpServletRequest request) {
        documentService.delete(requireUserId(me), id, TraceIdFilter.traceIdOf(request));
        return ResponseEntity.noContent().build();
    }

    private static UUID requireUserId(AuthenticatedUser me) {
        if (me == null) {
            throw new ApiException(ErrorCode.AUTHENTICATION_REQUIRED);
        }
        return me.id();
    }
}
