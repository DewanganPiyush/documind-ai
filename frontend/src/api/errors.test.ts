import axios, { AxiosError, AxiosHeaders } from 'axios';
import { describe, expect, it } from 'vitest';
import {
  ApiError,
  getUserFriendlyErrorMessage,
  isProblemDetail,
  isUnauthorizedSessionError,
  parseApiError,
  toFieldErrorMap,
} from './errors';

function makeAxiosError(
  status: number,
  data: unknown,
  headers: Record<string, string> = {},
  code = 'ERR_BAD_REQUEST',
): AxiosError {
  return new AxiosError('Request failed', code, undefined, undefined, {
    data,
    status,
    statusText: 'Error',
    headers: new AxiosHeaders(headers),
    config: { headers: new AxiosHeaders() },
  });
}

describe('ProblemDetail parsing and ApiError', () => {
  it('parses RFC 9457 ProblemDetail with fieldErrors, traceId, and existingDocumentId', () => {
    const err = makeAxiosError(409, {
      type: 'about:blank',
      title: 'Conflict',
      status: 409,
      detail: 'This document has already been uploaded',
      errorCode: 'DUPLICATE_DOCUMENT',
      timestamp: '2026-12-25T18:00:00Z',
      traceId: 'trace-123',
      existingDocumentId: 'doc-999',
      fieldErrors: [{ field: 'file', message: 'Duplicate PDF' }],
    });

    expect(isProblemDetail(err.response?.data)).toBe(true);
    const apiError = parseApiError(err);
    expect(apiError).toBeInstanceOf(ApiError);
    expect(apiError.status).toBe(409);
    expect(apiError.errorCode).toBe('DUPLICATE_DOCUMENT');
    expect(apiError.traceId).toBe('trace-123');
    expect(apiError.existingDocumentId).toBe('doc-999');
    expect(toFieldErrorMap(apiError)).toEqual({ file: 'Duplicate PDF' });
  });

  it('falls back to x-trace-id header and never exposes raw HTML error bodies', () => {
    const err = makeAxiosError(500, '<html><body>Secret stack trace</body></html>', {
      'x-trace-id': 'hdr-trace-456',
    });

    const apiError = parseApiError(err);
    expect(apiError.status).toBe(500);
    expect(apiError.errorCode).toBe('INTERNAL_ERROR');
    expect(apiError.traceId).toBe('hdr-trace-456');
    expect(apiError.detail).not.toContain('Secret stack trace');
  });

  it('classifies cancellation, timeouts, and network errors cleanly', () => {
    const canceled = parseApiError(new axios.CanceledError('aborted'));
    expect(canceled.isCanceled).toBe(true);
    expect(canceled.errorCode).toBe('REQUEST_CANCELED');

    const timedOut = parseApiError(new AxiosError('timeout', 'ECONNABORTED'));
    expect(timedOut.isTimeout).toBe(true);
    expect(timedOut.errorCode).toBe('REQUEST_TIMEOUT');

    const offline = parseApiError(new AxiosError('network down', 'ERR_NETWORK'));
    expect(offline.isNetworkError).toBe(true);
    expect(offline.errorCode).toBe('NETWORK_ERROR');
  });

  it('distinguishes login INVALID_CREDENTIALS from session-expired 401 errors', () => {
    const invalidCreds = new ApiError({
      status: 401,
      errorCode: 'INVALID_CREDENTIALS',
      title: 'Unauthorized',
      detail: 'Invalid email or password',
    });
    const revoked = new ApiError({
      status: 401,
      errorCode: 'TOKEN_REVOKED',
      title: 'Unauthorized',
      detail: 'Revoked',
    });

    expect(isUnauthorizedSessionError(invalidCreds)).toBe(false);
    expect(isUnauthorizedSessionError(revoked)).toBe(true);
    expect(getUserFriendlyErrorMessage(revoked)).toContain('ended');
  });
});
