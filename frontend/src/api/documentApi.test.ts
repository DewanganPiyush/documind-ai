import type { AxiosProgressEvent, AxiosRequestConfig } from 'axios';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { API_TIMEOUTS, apiClient } from './client';
import * as documentApi from './documentApi';

describe('documentApi', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  it('uploads FormData with upload timeout, AbortSignal, and clamped progress reporting', async () => {
    const controller = new AbortController();
    const file = new File(['%PDF-1.4\ncontent'], 'policy.pdf', { type: 'application/pdf' });
    const progressValues: number[] = [];
    const expectedResponse = {
      id: 'd-1',
      originalFilename: 'policy.pdf',
      status: 'UPLOADED' as const,
      sizeBytes: file.size,
      createdAt: '2026-12-26T00:00:00Z',
    };
    const postSpy = vi.spyOn(apiClient, 'post').mockResolvedValue({ data: expectedResponse });

    const result = await documentApi.upload(file, (percent) => progressValues.push(percent), controller.signal);

    expect(result).toEqual(expectedResponse);
    expect(postSpy).toHaveBeenCalledTimes(1);

    const [url, body, config] = postSpy.mock.calls[0] as [
      string,
      FormData,
      AxiosRequestConfig,
    ];
    expect(url).toBe('/documents/upload');
    expect(body).toBeInstanceOf(FormData);
    expect(body.get('file')).toBe(file);
    expect(config.timeout).toBe(API_TIMEOUTS.upload);
    expect(API_TIMEOUTS.upload).toBe(120_000);
    expect(config.signal).toBe(controller.signal);
    expect(typeof config.onUploadProgress).toBe('function');

    const emit = config.onUploadProgress!;
    emit({ loaded: 50, total: 100 } as AxiosProgressEvent);
    emit({ loaded: 150, total: 100 } as AxiosProgressEvent);
    emit({ loaded: -10, total: 100 } as AxiosProgressEvent);
    emit({ loaded: 50, total: 0 } as AxiosProgressEvent);
    emit({ loaded: 50 } as AxiosProgressEvent);

    expect(progressValues).toEqual([50, 100, 0]);
  });

  it('safely ignores upload progress events when no callback is provided', async () => {
    const file = new File(['%PDF-1.4'], 'quiet.pdf', { type: 'application/pdf' });
    const postSpy = vi.spyOn(apiClient, 'post').mockResolvedValue({ data: { id: 'd-2' } });

    await documentApi.upload(file);

    const config = postSpy.mock.calls[0]?.[2] as AxiosRequestConfig;
    expect(() => config.onUploadProgress?.({ loaded: 10, total: 20 } as AxiosProgressEvent)).not.toThrow();
  });

  it('omits undefined list parameters and forwards populated filters with AbortSignal', async () => {
    const controller = new AbortController();
    const getSpy = vi.spyOn(apiClient, 'get').mockResolvedValue({
      data: { content: [], page: 0, size: 20, totalElements: 0, totalPages: 0, last: true },
    });

    await documentApi.list();
    expect(getSpy).toHaveBeenNthCalledWith(1, '/documents', {
      params: {},
      signal: undefined,
    });

    await documentApi.list(
      { page: 2, size: 10, status: 'COMPLETED', sort: 'originalFilename,asc' },
      controller.signal,
    );
    expect(getSpy).toHaveBeenNthCalledWith(2, '/documents', {
      params: {
        page: 2,
        size: 10,
        status: 'COMPLETED',
        sort: 'originalFilename,asc',
      },
      signal: controller.signal,
    });
  });

  it('encodes document IDs and forwards AbortSignal on detail, status, reprocess, and remove', async () => {
    const controller = new AbortController();
    const getSpy = vi.spyOn(apiClient, 'get').mockResolvedValue({ data: { id: 'doc/1' } });
    const postSpy = vi.spyOn(apiClient, 'post').mockResolvedValue({
      data: { id: 'doc/1', status: 'UPLOADED' },
    });
    const deleteSpy = vi.spyOn(apiClient, 'delete').mockResolvedValue({ data: undefined });

    await documentApi.getDetail('doc/1', controller.signal);
    expect(getSpy).toHaveBeenNthCalledWith(1, '/documents/doc%2F1', { signal: controller.signal });

    await documentApi.getStatus('doc/1', controller.signal);
    expect(getSpy).toHaveBeenNthCalledWith(2, '/documents/doc%2F1/status', {
      signal: controller.signal,
    });

    await documentApi.reprocess('doc/1');
    expect(postSpy).toHaveBeenCalledWith('/documents/doc%2F1/reprocess');

    await expect(documentApi.remove('doc/1')).resolves.toBeUndefined();
    expect(deleteSpy).toHaveBeenCalledWith('/documents/doc%2F1');
  });
});
