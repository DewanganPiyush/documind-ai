import type {
  DocumentDetail,
  DocumentListParams,
  DocumentStatusResponse,
  DocumentSummary,
  DocumentUploadResponse,
  PageResponse,
} from '../types';
import { API_TIMEOUTS, apiClient } from './client';

export async function upload(
  file: File,
  onProgress?: (percent: number) => void,
  signal?: AbortSignal,
): Promise<DocumentUploadResponse> {
  const formData = new FormData();
  formData.append('file', file);

  const response = await apiClient.post<DocumentUploadResponse>('/documents/upload', formData, {
    timeout: API_TIMEOUTS.upload,
    signal,
    onUploadProgress: (event) => {
      if (!onProgress || !event.total || event.total <= 0) {
        return;
      }
      const percent = Math.min(100, Math.max(0, Math.round((event.loaded / event.total) * 100)));
      onProgress(percent);
    },
  });
  return response.data;
}

export async function list(
  params: DocumentListParams = {},
  signal?: AbortSignal,
): Promise<PageResponse<DocumentSummary>> {
  const query: Record<string, string | number> = {};
  if (params.page !== undefined) {
    query.page = params.page;
  }
  if (params.size !== undefined) {
    query.size = params.size;
  }
  if (params.status !== undefined) {
    query.status = params.status;
  }
  if (params.sort !== undefined) {
    query.sort = params.sort;
  }

  const response = await apiClient.get<PageResponse<DocumentSummary>>('/documents', {
    params: query,
    signal,
  });
  return response.data;
}

export async function getDetail(id: string, signal?: AbortSignal): Promise<DocumentDetail> {
  const response = await apiClient.get<DocumentDetail>(`/documents/${encodeURIComponent(id)}`, {
    signal,
  });
  return response.data;
}

export async function getStatus(
  id: string,
  signal?: AbortSignal,
): Promise<DocumentStatusResponse> {
  const response = await apiClient.get<DocumentStatusResponse>(
    `/documents/${encodeURIComponent(id)}/status`,
    { signal },
  );
  return response.data;
}

export async function reprocess(id: string): Promise<DocumentStatusResponse> {
  const response = await apiClient.post<DocumentStatusResponse>(
    `/documents/${encodeURIComponent(id)}/reprocess`,
  );
  return response.data;
}

export async function remove(id: string): Promise<void> {
  await apiClient.delete<void>(`/documents/${encodeURIComponent(id)}`);
}
