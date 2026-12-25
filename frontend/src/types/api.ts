/** Machine-readable error codes returned in RFC 9457 ProblemDetail responses. */
export type ErrorCode =
  | 'VALIDATION_FAILED'
  | 'MALFORMED_REQUEST'
  | 'AUTHENTICATION_REQUIRED'
  | 'INVALID_CREDENTIALS'
  | 'TOKEN_INVALID'
  | 'TOKEN_REVOKED'
  | 'ACCESS_DENIED'
  | 'NOT_FOUND'
  | 'METHOD_NOT_ALLOWED'
  | 'NOT_ACCEPTABLE'
  | 'EMAIL_ALREADY_EXISTS'
  | 'INVALID_FILE'
  | 'DUPLICATE_DOCUMENT'
  | 'INVALID_DOCUMENT_STATE'
  | 'DOCUMENT_BUSY'
  | 'DOCUMENT_NOT_READY'
  | 'DOCUMENT_REINDEX_REQUIRED'
  | 'CONVERSATION_CONFLICT'
  | 'FILE_TOO_LARGE'
  | 'UNSUPPORTED_MEDIA_TYPE'
  | 'CURRENT_PASSWORD_INCORRECT'
  | 'UPLOAD_FAILED'
  | 'UPLOAD_OUTCOME_UNKNOWN'
  | 'AI_PROVIDER_UNAVAILABLE'
  | 'AI_PROVIDER_TIMEOUT'
  | 'INTERNAL_ERROR';

export interface FieldError {
  readonly field: string;
  readonly message: string;
}

/** RFC 9457 ProblemDetail body produced by backend MVC, security, and error handlers. */
export interface ProblemDetail {
  readonly type: string;
  readonly title: string;
  readonly status: number;
  readonly detail: string;
  readonly instance?: string;
  readonly errorCode: ErrorCode | string;
  readonly timestamp: string;
  readonly traceId?: string;
  readonly fieldErrors?: readonly FieldError[];
  readonly existingDocumentId?: string;
}

/** Standard paginated API wrapper matching com.documind.common.web.PageResponse. */
export interface PageResponse<T> {
  readonly content: readonly T[];
  readonly page: number;
  readonly size: number;
  readonly totalElements: number;
  readonly totalPages: number;
  readonly last: boolean;
}
