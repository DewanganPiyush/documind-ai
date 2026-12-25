import axios from 'axios';
import type { ErrorCode, FieldError, ProblemDetail } from '../types';

export type ClientErrorCode =
  | ErrorCode
  | 'NETWORK_ERROR'
  | 'REQUEST_TIMEOUT'
  | 'REQUEST_CANCELED'
  | 'UNKNOWN_ERROR';

export interface ApiErrorInit {
  readonly status: number | null;
  readonly errorCode: ClientErrorCode | string;
  readonly title: string;
  readonly detail: string;
  readonly traceId?: string;
  readonly fieldErrors?: readonly FieldError[];
  readonly existingDocumentId?: string;
  readonly isCanceled?: boolean;
  readonly isTimeout?: boolean;
  readonly isNetworkError?: boolean;
}

/** Normalized error thrown by the shared Axios client for all failed or canceled requests. */
export class ApiError extends Error {
  readonly status: number | null;
  readonly errorCode: ClientErrorCode | string;
  readonly title: string;
  readonly detail: string;
  readonly traceId?: string;
  readonly fieldErrors: readonly FieldError[];
  readonly existingDocumentId?: string;
  readonly isCanceled: boolean;
  readonly isTimeout: boolean;
  readonly isNetworkError: boolean;

  constructor(init: ApiErrorInit) {
    super(init.detail);
    this.name = 'ApiError';
    this.status = init.status;
    this.errorCode = init.errorCode;
    this.title = init.title;
    this.detail = init.detail;
    this.traceId = init.traceId;
    this.fieldErrors = init.fieldErrors ? [...init.fieldErrors] : [];
    this.existingDocumentId = init.existingDocumentId;
    this.isCanceled = init.isCanceled ?? false;
    this.isTimeout = init.isTimeout ?? false;
    this.isNetworkError = init.isNetworkError ?? false;
  }
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function parseFieldErrors(value: unknown): readonly FieldError[] {
  if (!Array.isArray(value)) {
    return [];
  }
  const result: FieldError[] = [];
  for (const item of value) {
    if (
      isRecord(item) &&
      typeof item.field === 'string' &&
      item.field.trim().length > 0 &&
      typeof item.message === 'string' &&
      item.message.trim().length > 0
    ) {
      result.push({ field: item.field, message: item.message });
    }
  }
  return result;
}

function readHeaderValue(headers: unknown, name: string): string | undefined {
  if (!isRecord(headers)) {
    return undefined;
  }
  const target = name.toLowerCase();
  for (const [key, value] of Object.entries(headers)) {
    if (key.toLowerCase() === target && typeof value === 'string' && value.trim().length > 0) {
      return value.trim();
    }
  }
  return undefined;
}

function fallbackForStatus(status: number): { errorCode: ClientErrorCode; title: string; detail: string } {
  switch (status) {
    case 400:
      return {
        errorCode: 'MALFORMED_REQUEST',
        title: 'Bad Request',
        detail: 'The request could not be processed. Please check your input and try again.',
      };
    case 401:
      return {
        errorCode: 'AUTHENTICATION_REQUIRED',
        title: 'Unauthorized',
        detail: 'Your session is invalid or has expired. Please sign in again.',
      };
    case 403:
      return {
        errorCode: 'ACCESS_DENIED',
        title: 'Forbidden',
        detail: 'You do not have permission to perform this action.',
      };
    case 404:
      return {
        errorCode: 'NOT_FOUND',
        title: 'Not Found',
        detail: 'The requested resource was not found.',
      };
    case 409:
      return {
        errorCode: 'INTERNAL_ERROR',
        title: 'Conflict',
        detail: 'The request conflicted with the current state of the resource.',
      };
    case 413:
      return {
        errorCode: 'FILE_TOO_LARGE',
        title: 'Content Too Large',
        detail: 'The uploaded file exceeds the maximum allowed size of 20 MB.',
      };
    case 422:
      return {
        errorCode: 'VALIDATION_FAILED',
        title: 'Unprocessable Content',
        detail: 'The submitted data could not be accepted. Please review and try again.',
      };
    case 503:
      return {
        errorCode: 'AI_PROVIDER_UNAVAILABLE',
        title: 'Service Unavailable',
        detail: 'The service is temporarily unavailable. Please try again shortly.',
      };
    case 504:
      return {
        errorCode: 'AI_PROVIDER_TIMEOUT',
        title: 'Gateway Timeout',
        detail: 'The request timed out waiting for an upstream service. Please try again.',
      };
    default:
      return {
        errorCode: 'INTERNAL_ERROR',
        title: 'Request Failed',
        detail: 'An unexpected error occurred. Please try again later.',
      };
  }
}

export function isProblemDetail(value: unknown): value is ProblemDetail {
  if (!isRecord(value)) {
    return false;
  }
  return (
    typeof value.status === 'number' &&
    typeof value.detail === 'string' &&
    typeof value.errorCode === 'string'
  );
}

/**
 * Converts any thrown Axios, Abort, or unknown error into a safe {@link ApiError}.
 * Never exposes raw HTML error pages, stack traces, or internal Axios diagnostics.
 */
export function parseApiError(error: unknown): ApiError {
  if (error instanceof ApiError) {
    return error;
  }

  if (
    axios.isCancel(error) ||
    (error instanceof Error && error.name === 'AbortError')
  ) {
    return new ApiError({
      status: null,
      errorCode: 'REQUEST_CANCELED',
      title: 'Request Canceled',
      detail: 'The request was canceled.',
      isCanceled: true,
    });
  }

  if (axios.isAxiosError(error)) {
    if (error.code === 'ERR_CANCELED') {
      return new ApiError({
        status: null,
        errorCode: 'REQUEST_CANCELED',
        title: 'Request Canceled',
        detail: 'The request was canceled.',
        isCanceled: true,
      });
    }

    if (error.code === 'ECONNABORTED' || error.code === 'ETIMEDOUT') {
      return new ApiError({
        status: null,
        errorCode: 'REQUEST_TIMEOUT',
        title: 'Request Timed Out',
        detail: 'The request took too long to complete. Please try again.',
        isTimeout: true,
      });
    }

    const response = error.response;
    if (!response) {
      return new ApiError({
        status: null,
        errorCode: 'NETWORK_ERROR',
        title: 'Network Error',
        detail: 'Unable to reach the server. Check your connection and try again.',
        isNetworkError: true,
      });
    }

    const headerTraceId = readHeaderValue(response.headers, 'x-trace-id');
    const data: unknown = response.data;

    if (isProblemDetail(data)) {
      const traceId =
        typeof data.traceId === 'string' && data.traceId.trim().length > 0
          ? data.traceId.trim()
          : headerTraceId;
      const existingDocumentId =
        typeof data.existingDocumentId === 'string' && data.existingDocumentId.trim().length > 0
          ? data.existingDocumentId.trim()
          : undefined;
      return new ApiError({
        status: data.status,
        errorCode: data.errorCode,
        title: typeof data.title === 'string' && data.title.trim().length > 0 ? data.title : 'Error',
        detail: data.detail,
        traceId,
        fieldErrors: parseFieldErrors(data.fieldErrors),
        existingDocumentId,
      });
    }

    const fallback = fallbackForStatus(response.status);
    return new ApiError({
      status: response.status,
      errorCode: fallback.errorCode,
      title: fallback.title,
      detail: fallback.detail,
      traceId: headerTraceId,
    });
  }

  return new ApiError({
    status: null,
    errorCode: 'UNKNOWN_ERROR',
    title: 'Unexpected Error',
    detail: 'An unexpected error occurred. Please try again.',
  });
}

/** Converts ProblemDetail fieldErrors into a field -> first message lookup map. */
export function toFieldErrorMap(error: ApiError): Record<string, string> {
  const map: Record<string, string> = {};
  for (const fieldError of error.fieldErrors) {
    if (!(fieldError.field in map)) {
      map[fieldError.field] = fieldError.message;
    }
  }
  return map;
}

/** Returns true when a 401 represents an invalid/expired/revoked session rather than bad login credentials. */
export function isUnauthorizedSessionError(error: ApiError): boolean {
  return error.status === 401 && error.errorCode !== 'INVALID_CREDENTIALS';
}

/** Returns a safe, user-facing error message for display in banners and toasts. */
export function getUserFriendlyErrorMessage(error: ApiError): string {
  switch (error.errorCode) {
    case 'NETWORK_ERROR':
      return 'Unable to reach the server. Check your connection and try again.';
    case 'REQUEST_TIMEOUT':
      return 'The request took too long to complete. Please try again.';
    case 'TOKEN_REVOKED':
      return 'Your session was ended. Please sign in again.';
    case 'TOKEN_INVALID':
    case 'AUTHENTICATION_REQUIRED':
      return 'Your session has expired. Please sign in again.';
    case 'INVALID_CREDENTIALS':
      return 'Invalid email or password.';
    case 'FILE_TOO_LARGE':
      return 'The uploaded file exceeds the maximum allowed size of 20 MB.';
    case 'UPLOAD_OUTCOME_UNKNOWN':
      return 'Upload status could not be confirmed. Check your documents list before uploading again.';
    case 'CONVERSATION_CONFLICT':
      return 'Another message was processed in this conversation concurrently. Please retry.';
    case 'AI_PROVIDER_TIMEOUT':
      return 'The AI provider timed out while generating a response. Please try again.';
    case 'AI_PROVIDER_UNAVAILABLE':
      return 'The AI provider is temporarily unavailable. Please try again.';
    default:
      return error.detail || 'An unexpected error occurred. Please try again.';
  }
}
