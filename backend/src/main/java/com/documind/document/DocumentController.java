package com.documind.document;

import com.documind.auth.AuthenticatedUser;
import com.documind.common.exception.ApiException;
import com.documind.common.exception.ErrorCode;
import com.documind.common.web.TraceIdFilter;
import com.documind.document.dto.DocumentUploadResponse;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * Document API controller. In Phase 3b Checkpoint 2 only {@code POST /api/v1/documents/upload} is exposed;
 * listing, detail, status, reprocessing and deletion endpoints arrive in Checkpoint 7.
 *
 * <p>The owner is always resolved from {@link AuthenticatedUser}; no {@code userId} parameter is accepted,
 * and neither storage keys nor physical filesystem paths are returned.
 */
@RestController
@RequestMapping("/api/v1/documents")
public class DocumentController {

    private final DocumentUploadService uploadService;

    public DocumentController(DocumentUploadService uploadService) {
        this.uploadService = uploadService;
    }

    /** {@code 202 Accepted} with {@code Location} and {@link DocumentUploadResponse}. */
    @PostMapping(path = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<DocumentUploadResponse> upload(
            @AuthenticationPrincipal AuthenticatedUser me,
            @RequestPart(value = "file", required = false) MultipartFile file,
            HttpServletRequest request) {
        if (me == null) {
            throw new ApiException(ErrorCode.AUTHENTICATION_REQUIRED);
        }
        DocumentUploadResponse response = uploadService.upload(me.id(), file, TraceIdFilter.traceIdOf(request));
        return ResponseEntity.accepted()
                .location(URI.create("/api/v1/documents/" + response.id()))
                .body(response);
    }
}
