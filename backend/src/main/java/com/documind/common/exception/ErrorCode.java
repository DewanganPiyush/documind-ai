package com.documind.common.exception;

import org.springframework.http.HttpStatus;

/**
 * Stable, machine-readable error codes returned in the {@code errorCode} field of every error response
 * (docs/api-documentation.md, §6.1). Clients branch on these codes, never on the human-readable text.
 *
 * <p>Each code has an HTTP status and a default, user-safe detail message. Detail messages never contain
 * submitted values, exception messages or other internal information.
 */
public enum ErrorCode {

    VALIDATION_FAILED(HttpStatus.BAD_REQUEST, "Request validation failed"),
    MALFORMED_REQUEST(HttpStatus.BAD_REQUEST, "The request could not be read"),
    AUTHENTICATION_REQUIRED(HttpStatus.UNAUTHORIZED, "Authentication is required to access this resource"),
    INVALID_CREDENTIALS(HttpStatus.UNAUTHORIZED, "Invalid email or password"),
    TOKEN_INVALID(HttpStatus.UNAUTHORIZED, "The access token is invalid or has expired"),
    TOKEN_REVOKED(HttpStatus.UNAUTHORIZED, "The access token is no longer valid. Please log in again"),
    ACCESS_DENIED(HttpStatus.FORBIDDEN, "You do not have permission to access this resource"),
    NOT_FOUND(HttpStatus.NOT_FOUND, "The requested resource was not found"),
    METHOD_NOT_ALLOWED(HttpStatus.METHOD_NOT_ALLOWED, "The HTTP method is not supported for this resource"),
    NOT_ACCEPTABLE(HttpStatus.NOT_ACCEPTABLE, "The requested response format is not supported"),
    EMAIL_ALREADY_EXISTS(HttpStatus.CONFLICT, "An account with this email already exists"),
    INVALID_FILE(HttpStatus.BAD_REQUEST, "The uploaded file is not a valid PDF"),
    DUPLICATE_DOCUMENT(HttpStatus.CONFLICT, "This document has already been uploaded"),
    INVALID_DOCUMENT_STATE(HttpStatus.CONFLICT, "The document cannot be reprocessed in its current state"),
    DOCUMENT_BUSY(HttpStatus.CONFLICT, "The document is currently being processed. Please try again shortly"),
    DOCUMENT_NOT_READY(HttpStatus.CONFLICT, "The document is not ready for questioning yet"),
    DOCUMENT_REINDEX_REQUIRED(HttpStatus.CONFLICT,
            "The document must be reprocessed with the active embedding profile before questioning"),
    CONVERSATION_CONFLICT(HttpStatus.CONFLICT,
            "Another message was processed in this conversation concurrently. Please retry"),
    FILE_TOO_LARGE(HttpStatus.CONTENT_TOO_LARGE, "The uploaded file exceeds the maximum allowed size"),
    UNSUPPORTED_MEDIA_TYPE(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "The request content type is not supported"),
    CURRENT_PASSWORD_INCORRECT(HttpStatus.UNPROCESSABLE_CONTENT, "The current password is incorrect"),
    UPLOAD_FAILED(HttpStatus.SERVICE_UNAVAILABLE, "Upload could not be completed. Please try again"),
    UPLOAD_OUTCOME_UNKNOWN(HttpStatus.SERVICE_UNAVAILABLE,
            "Upload status could not be confirmed. Check your documents list before uploading again."),
    AI_PROVIDER_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE,
            "The AI provider is temporarily unavailable. Please try again"),
    AI_PROVIDER_TIMEOUT(HttpStatus.GATEWAY_TIMEOUT,
            "The AI provider timed out while generating a response. Please try again"),
    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR,
            "An unexpected error occurred. Quote the traceId if you report this problem.");

    private final HttpStatus status;
    private final String defaultDetail;

    ErrorCode(HttpStatus status, String defaultDetail) {
        this.status = status;
        this.defaultDetail = defaultDetail;
    }

    public HttpStatus status() {
        return status;
    }

    public String defaultDetail() {
        return defaultDetail;
    }

    /**
     * Maps a framework- or container-level HTTP status to a generic code. Used when Spring MVC or the servlet
     * container rejects a request before any of our code could choose a more specific code.
     *
     * @return the matching code, or {@link #INTERNAL_ERROR} for 5xx and any status without a generic code
     */
    public static ErrorCode forHttpStatus(int status) {
        return switch (status) {
            case 400 -> MALFORMED_REQUEST;
            case 401 -> AUTHENTICATION_REQUIRED;
            case 403 -> ACCESS_DENIED;
            case 404 -> NOT_FOUND;
            case 405 -> METHOD_NOT_ALLOWED;
            case 406 -> NOT_ACCEPTABLE;
            case 413 -> FILE_TOO_LARGE;
            case 415 -> UNSUPPORTED_MEDIA_TYPE;
            default -> INTERNAL_ERROR;
        };
    }
}
