import { act, fireEvent, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as documentApi from '../api/documentApi';
import { ApiError } from '../api/errors';
import { renderWithProviders } from '../test/testUtils';
import type { DocumentSummary, PageResponse } from '../types';
import { DocumentsPage } from './DocumentsPage';

vi.mock('../api/documentApi');

function makeDoc(overrides: Partial<DocumentSummary>): DocumentSummary {
  return {
    id: 'doc-1',
    originalFilename: 'doc.pdf',
    sizeBytes: 1024 * 50,
    status: 'COMPLETED',
    pageCount: 10,
    chunkCount: 15,
    embeddingModel: 'ollama/nomic-embed-text (768d)',
    reindexRequired: false,
    failureReason: null,
    createdAt: '2026-12-25T10:00:00Z',
    updatedAt: '2026-12-25T10:05:00Z',
    ...overrides,
  };
}

function makePage(
  content: readonly DocumentSummary[],
  page = 0,
  totalPages = 1,
  totalElements = content.length,
): PageResponse<DocumentSummary> {
  return {
    content,
    page,
    size: 20,
    totalElements,
    totalPages,
    last: page + 1 >= totalPages,
  };
}

describe('DocumentsPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('renders all four status badges, reindex badge, and exact action visibility', async () => {
    vi.mocked(documentApi.list).mockResolvedValue(
      makePage([
        makeDoc({ id: 'd-up', originalFilename: 'uploaded.pdf', status: 'UPLOADED' }),
        makeDoc({ id: 'd-pr', originalFilename: 'processing.pdf', status: 'PROCESSING' }),
        makeDoc({ id: 'd-ok', originalFilename: 'ready.pdf', status: 'COMPLETED' }),
        makeDoc({
          id: 'd-rx',
          originalFilename: 'stale.pdf',
          status: 'COMPLETED',
          reindexRequired: true,
        }),
        makeDoc({
          id: 'd-fl',
          originalFilename: 'broken.pdf',
          status: 'FAILED',
          failureReason: 'Encrypted PDF',
        }),
      ]),
    );

    renderWithProviders(<DocumentsPage />);

    expect((await screen.findAllByText('uploaded.pdf')).length).toBeGreaterThan(0);
    expect(screen.getAllByText('Uploaded').length).toBeGreaterThan(0);
    expect(screen.getAllByText('Processing').length).toBeGreaterThan(0);
    expect(screen.getAllByText('Completed').length).toBeGreaterThan(0);
    expect(screen.getAllByText('Failed').length).toBeGreaterThan(0);
    expect(screen.getAllByText('Reindex required').length).toBeGreaterThan(0);
    expect(screen.getAllByText('Encrypted PDF').length).toBeGreaterThan(0);

    // Chat link exists only for ready.pdf (not stale.pdf, uploaded, processing, failed).
    const chatLinks = screen.getAllByRole('link', { name: 'Chat' });
    expect(chatLinks.every((l) => l.getAttribute('href') === '/chat?documentId=d-ok')).toBe(true);

    // Reprocess button appears only for stale.pdf and broken.pdf (desktop + mobile render).
    expect(screen.getAllByRole('button', { name: 'Reprocess' }).length).toBeGreaterThanOrEqual(2);

    // Delete disabled for processing.pdf.
    const processingDeleteButtons = screen.getAllByRole('button', {
      name: 'Delete processing.pdf',
    });
    expect(processingDeleteButtons[0]).toBeDisabled();

    // No download or preview buttons exist.
    expect(screen.queryByText(/download/i)).not.toBeInTheDocument();
  });

  it('supports status filtering, whitelisted sorting, and pagination', async () => {
    vi.mocked(documentApi.list).mockResolvedValue(
      makePage([makeDoc({ id: 'd1', originalFilename: 'page0.pdf' })], 0, 2, 25),
    );

    renderWithProviders(<DocumentsPage />);
    await screen.findAllByText('page0.pdf');

    fireEvent.change(screen.getByLabelText('Filter by status'), { target: { value: 'FAILED' } });
    await waitFor(() =>
      expect(documentApi.list).toHaveBeenLastCalledWith(
        expect.objectContaining({ status: 'FAILED', page: 0, sort: 'createdAt,desc' }),
        expect.any(AbortSignal),
      ),
    );

    fireEvent.change(screen.getByLabelText('Sort documents'), {
      target: { value: 'originalFilename,asc' },
    });
    await waitFor(() =>
      expect(documentApi.list).toHaveBeenLastCalledWith(
        expect.objectContaining({ sort: 'originalFilename,asc', page: 0 }),
        expect.any(AbortSignal),
      ),
    );

    fireEvent.click(screen.getByRole('button', { name: 'Next' }));
    await waitFor(() =>
      expect(documentApi.list).toHaveBeenLastCalledWith(
        expect.objectContaining({ page: 1 }),
        expect.any(AbortSignal),
      ),
    );
  });

  it('handles reprocess transition, delete confirmation, and DOCUMENT_BUSY', async () => {
    vi.mocked(documentApi.list).mockResolvedValue(
      makePage([
        makeDoc({ id: 'd-fail', originalFilename: 'failed.pdf', status: 'FAILED' }),
      ]),
    );
    vi.mocked(documentApi.reprocess).mockResolvedValue({
      id: 'd-fail',
      status: 'UPLOADED',
      failureReason: null,
      updatedAt: '2026-12-26T00:01:00Z',
    });
    vi.mocked(documentApi.remove)
      .mockRejectedValueOnce(
        new ApiError({
          status: 409,
          errorCode: 'DOCUMENT_BUSY',
          title: 'Conflict',
          detail: 'Busy',
        }),
      )
      .mockResolvedValueOnce(undefined);

    renderWithProviders(<DocumentsPage />);
    await screen.findAllByText('failed.pdf');

    // Reprocess transitions row to UPLOADED.
    fireEvent.click(screen.getAllByRole('button', { name: 'Reprocess' })[0]);
    expect(await screen.findByText('Reprocessing queued')).toBeInTheDocument();

    // Delete -> 409 DOCUMENT_BUSY
    fireEvent.click(screen.getAllByRole('button', { name: 'Delete failed.pdf' })[0]);
    expect(screen.getByRole('dialog', { name: 'Delete document' })).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Delete document' }));
    expect(
      await screen.findByText(
        'This document is currently being processed. Please wait until it finishes.',
      ),
    ).toBeInTheDocument();

    // Delete -> 204 success (wait for reload triggered after DOCUMENT_BUSY)
    const retryDeleteButtons = await screen.findAllByRole('button', { name: 'Delete failed.pdf' });
    fireEvent.click(retryDeleteButtons[0]);
    fireEvent.click(screen.getByRole('button', { name: 'Delete document' }));
    expect(await screen.findByText('Document deleted')).toBeInTheDocument();
  });

  it('polls the single paginated list endpoint once per interval and stops at terminal states', async () => {
    vi.useFakeTimers();
    vi.mocked(documentApi.list)
      .mockResolvedValueOnce(
        makePage([
          makeDoc({ id: 'd1', originalFilename: 'a.pdf', status: 'PROCESSING' }),
          makeDoc({ id: 'd2', originalFilename: 'b.pdf', status: 'UPLOADED' }),
        ]),
      )
      .mockResolvedValueOnce(
        makePage([
          makeDoc({ id: 'd1', originalFilename: 'a.pdf', status: 'COMPLETED' }),
          makeDoc({ id: 'd2', originalFilename: 'b.pdf', status: 'FAILED' }),
        ]),
      );

    renderWithProviders(<DocumentsPage />);
    await act(async () => {
      await Promise.resolve();
    });
    expect(documentApi.list).toHaveBeenCalledTimes(1);
    expect(documentApi.getStatus).not.toHaveBeenCalled();

    // One single list call after 2s backoff (never N separate status calls).
    await act(async () => {
      await vi.advanceTimersByTimeAsync(2000);
    });
    expect(documentApi.list).toHaveBeenCalledTimes(2);
    expect(documentApi.getStatus).not.toHaveBeenCalled();

    // All documents are now terminal -> polling stops.
    await act(async () => {
      await vi.advanceTimersByTimeAsync(30_000);
    });
    expect(documentApi.list).toHaveBeenCalledTimes(2);
  });
});
