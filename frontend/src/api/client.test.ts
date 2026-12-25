import { AxiosHeaders, type AxiosResponse, type InternalAxiosRequestConfig } from 'axios';
import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  API_TIMEOUTS,
  DEFAULT_API_BASE_URL,
  configureApiAuth,
  createApiClient,
  resetApiAuth,
  resolveApiBaseUrl,
  type ApiRequestConfig,
} from './client';
import { ApiError } from './errors';

function makeProblemResponse(
  config: InternalAxiosRequestConfig,
  status: number,
  errorCode: string,
  detail: string,
): AxiosResponse {
  return {
    config,
    status,
    statusText: 'Error',
    headers: new AxiosHeaders(),
    data: {
      type: 'about:blank',
      title: 'Error',
      status,
      detail,
      errorCode,
      timestamp: '2026-12-25T18:00:00Z',
      traceId: 'trace-abc',
    },
  };
}

describe('shared Axios API client', () => {
  afterEach(() => {
    resetApiAuth();
  });

  it('defaults to same-origin /api/v1 and trims configured trailing slashes', () => {
    expect(resolveApiBaseUrl(undefined)).toBe(DEFAULT_API_BASE_URL);
    expect(resolveApiBaseUrl('   ')).toBe('/api/v1');
    expect(resolveApiBaseUrl(' /custom/api/v1/// ')).toBe('/custom/api/v1');
    expect(API_TIMEOUTS.chat).toBeGreaterThan(128_000);
    expect(API_TIMEOUTS.chat).toBeLessThan(180_000);
  });

  it('attaches Bearer token on protected endpoints and skips auth on login/register/skipAuth', async () => {
    configureApiAuth({ getToken: () => 'jwt-token-value', onUnauthorized: vi.fn() });
    const capturedHeaders: Array<string | undefined> = [];

    const client = createApiClient('/api/v1');
    client.defaults.adapter = async (config) => {
      capturedHeaders.push(config.headers.get('Authorization') as string | undefined);
      return {
        config,
        status: 200,
        statusText: 'OK',
        headers: new AxiosHeaders(),
        data: { ok: true },
      };
    };

    await client.get('/documents');
    await client.post('/auth/login', { email: 'a@b.com', password: 'x' });
    await client.post('/auth/register', { fullName: 'A', email: 'a@b.com', password: 'x' });
    await client.get('/health', { skipAuth: true } as ApiRequestConfig);

    expect(capturedHeaders[0]).toBe('Bearer jwt-token-value');
    expect(capturedHeaders[1]).toBeUndefined();
    expect(capturedHeaders[2]).toBeUndefined();
    expect(capturedHeaders[3]).toBeUndefined();
  });

  it('disables explicit/default Content-Type header and preserves FormData payload on uploads', async () => {
    const client = createApiClient('/api/v1');
    let observedContentType: unknown;
    let observedIsFormData = false;
    client.defaults.adapter = async (config) => {
      observedContentType = config.headers.get('Content-Type');
      observedIsFormData = config.data instanceof FormData;
      return {
        config,
        status: 202,
        statusText: 'Accepted',
        headers: new AxiosHeaders(),
        data: { id: '1' },
      };
    };

    const formData = new FormData();
    formData.append('file', new Blob(['%PDF-1.7'], { type: 'application/pdf' }), 'sample.pdf');
    await client.post('/documents/upload', formData, {
      headers: { 'Content-Type': 'application/json' },
    });

    expect(observedContentType).toBe(false);
    expect(observedIsFormData).toBe(true);
  });

  it('deduplicates concurrent 401 callbacks and ignores 401 on /auth/login', async () => {
    const onUnauthorized = vi.fn();
    configureApiAuth({ getToken: () => 'expired-token', onUnauthorized });

    const client = createApiClient('/api/v1');
    client.defaults.adapter = async (config) => {
      const isLogin = config.url?.includes('/auth/login');
      const response = makeProblemResponse(
        config,
        401,
        isLogin ? 'INVALID_CREDENTIALS' : 'TOKEN_REVOKED',
        isLogin ? 'Invalid email or password' : 'Revoked',
      );
      throw Object.assign(new Error('Unauthorized'), {
        isAxiosError: true,
        config,
        response,
      });
    };

    await expect(client.post('/auth/login', {})).rejects.toBeInstanceOf(ApiError);
    expect(onUnauthorized).not.toHaveBeenCalled();

    const results = await Promise.allSettled([
      client.get('/users/me'),
      client.get('/dashboard/summary'),
    ]);
    expect(results.every((r) => r.status === 'rejected' && r.reason instanceof ApiError)).toBe(true);
    expect(onUnauthorized).toHaveBeenCalledTimes(1);
    expect(onUnauthorized.mock.calls[0][0].errorCode).toBe('TOKEN_REVOKED');
  });
});
