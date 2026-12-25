import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as documentApi from '../api/documentApi';
import { ApiError } from '../api/errors';
import { ToastProvider } from '../components/ui';
import type { DocumentDetail } from '../types';
import { DocumentDetailPage } from './DocumentDetailPage';

vi.mock('../api/documentApi');

function makeDetail(overrides: Partial<DocumentDetail> = {}): DocumentDetail {
  return {
    id: 'doc-42',
    originalFilename: 'handbook.pdf',
    sizeBytes: 1_834_221,
    status: 'COMPLETED',
    pageCount: 25,
    chunkCount: 30,
    embeddingModel: 'ollama/nomic-embed-text@sha256:abc (768d, doc-v1/query-v1)',
    reindexRequired: false,
    processingAttempts: 1,
    failureReason: null,
    processingStartedAt: '2026-12-25T10:00:00Z',
    processingCompletedAt: '2026-12-25T10:01:00Z',
    createdAt: '2026-12-25T09:59:00Z',
    updatedAt: '2026-12-25T10:01:00Z',
    ...overrides,
  };
}

function renderDetail(id = 'doc-42') {
  return render(
    <MemoryRouter initialEntries={[`/documents/${id}`]}>
      <ToastProvider>
        <Routes>
          <Route path="/documents/:documentId" element={<DocumentDetailPage />} />
          <Route path="/documents" element={<div>DocumentsListTarget</div>} />
        </Routes>
      </ToastProvider>
    </MemoryRouter>,
  );
}

describe('DocumentDetailPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('displays full metadata for completed documents and handles 404 cleanly', async () => {
    vi.mocked(documentApi.getDetail).mockResolvedValueOnce(makeDetail());
    renderDetail();

    expect(await screen.findByRole('heading', { name: 'handbook.pdf' })).toBeInTheDocument();
    expect(screen.getByText('25')).toBeInTheDocument();
    expect(screen.getByText('30')).toBeInTheDocument();
    expect(screen.getByText(/nomic-embed-text/)).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Chat with this document' })).toHaveAttribute(
      'href',
      '/chat?documentId=doc-42',
    );

    vi.mocked(documentApi.getDetail).mockRejectedValueOnce(
      new ApiError({
        status: 404,
        errorCode: 'NOT_FOUND',
        title: 'Not Found',
        detail: 'Missing',
      }),
    );
    renderDetail('missing-id');
    expect(await screen.findByRole('heading', { name: 'Document not found' })).toBeInTheDocument();
  });

  it('shows FAILED details and reindex-required warning, and supports reprocess and delete', async () => {
    vi.mocked(documentApi.getDetail).mockResolvedValue(
      makeDetail({
        status: 'FAILED',
        failureReason: 'No extractable text found.',
        reindexRequired: true,
      }),
    );
    vi.mocked(documentApi.reprocess).mockResolvedValue({
      id: 'doc-42',
      status: 'UPLOADED',
      failureReason: null,
      updatedAt: '2026-12-26T00:00:00Z',
    });
    vi.mocked(documentApi.remove).mockResolvedValue(undefined);

    renderDetail();
    expect(await screen.findByText('No extractable text found.')).toBeInTheDocument();
    expect(screen.getByText('Reindexing required')).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'Chat with this document' })).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Reprocess document' }));
    expect(await screen.findByText('Reprocessing queued')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Delete document' }));
    const confirmButtons = screen.getAllByRole('button', { name: 'Delete document' });
    fireEvent.click(confirmButtons[confirmButtons.length - 1]);
    await waitFor(() => expect(screen.getByText('DocumentsListTarget')).toBeInTheDocument());
  });

  it('polls GET /documents/{id}/status and refreshes full metadata when COMPLETED', async () => {
    vi.useFakeTimers();
    vi.mocked(documentApi.getDetail)
      .mockResolvedValueOnce(makeDetail({ status: 'PROCESSING', pageCount: null, chunkCount: null }))
      .mockResolvedValueOnce(makeDetail({ status: 'COMPLETED', pageCount: 25, chunkCount: 30 }));
    vi.mocked(documentApi.getStatus).mockResolvedValueOnce({
      id: 'doc-42',
      status: 'COMPLETED',
      failureReason: null,
      updatedAt: '2026-12-26T00:01:00Z',
    });

    renderDetail();
    await act(async () => {
      await Promise.resolve();
    });
    expect(documentApi.getDetail).toHaveBeenCalledTimes(1);

    await act(async () => {
      await vi.advanceTimersByTimeAsync(2000);
    });
    expect(documentApi.getStatus).toHaveBeenCalledTimes(1);
    expect(documentApi.getDetail).toHaveBeenCalledTimes(2);
    expect(screen.getByText('25')).toBeInTheDocument();

    // Terminal state -> stops polling.
    await act(async () => {
      await vi.advanceTimersByTimeAsync(20_000);
    });
    expect(documentApi.getStatus).toHaveBeenCalledTimes(1);
  });
});
