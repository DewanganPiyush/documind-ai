import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import * as conversationApi from '../../api/conversationApi';
import * as documentApi from '../../api/documentApi';
import { ApiError } from '../../api/errors';
import type { DocumentSummary } from '../../types';
import { NewConversationModal } from './NewConversationModal';

vi.mock('../../api/conversationApi');
vi.mock('../../api/documentApi');

function makeDoc(overrides: Partial<DocumentSummary>): DocumentSummary {
  return {
    id: 'doc-1',
    originalFilename: 'handbook.pdf',
    sizeBytes: 1000,
    status: 'COMPLETED',
    pageCount: 10,
    chunkCount: 10,
    embeddingModel: 'nomic',
    reindexRequired: false,
    failureReason: null,
    createdAt: '2026-12-25T10:00:00Z',
    updatedAt: '2026-12-25T10:00:00Z',
    ...overrides,
  };
}

function renderModal(props: Partial<Parameters<typeof NewConversationModal>[0]> = {}) {
  const onClose = vi.fn();
  const onCreated = vi.fn();
  render(
    <MemoryRouter>
      <NewConversationModal open onClose={onClose} onCreated={onCreated} {...props} />
    </MemoryRouter>,
  );
  return { onClose, onCreated };
}

describe('NewConversationModal', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('creates an all-documents conversation by default', async () => {
    vi.mocked(documentApi.list).mockResolvedValue({
      content: [],
      page: 0,
      size: 100,
      totalElements: 0,
      totalPages: 0,
      last: true,
    });
    vi.mocked(conversationApi.create).mockResolvedValue({
      id: 'c-new',
      title: 'My Chat',
      documentId: null,
      documentName: null,
      createdAt: '2026-12-26T00:00:00Z',
      updatedAt: '2026-12-26T00:00:00Z',
    });

    const { onCreated } = renderModal();
    fireEvent.change(screen.getByLabelText(/Title/i), { target: { value: 'My Chat' } });
    fireEvent.click(screen.getByRole('button', { name: 'Create conversation' }));

    await waitFor(() =>
      expect(conversationApi.create).toHaveBeenCalledWith({
        title: 'My Chat',
        documentId: null,
      }),
    );
    expect(onCreated).toHaveBeenCalledTimes(1);
  });

  it('supports document-specific deep link, disables reindex-required docs, and validates title', async () => {
    vi.mocked(documentApi.list).mockResolvedValue({
      content: [
        makeDoc({ id: 'doc-ready', originalFilename: 'ready.pdf', reindexRequired: false }),
        makeDoc({ id: 'doc-stale', originalFilename: 'stale.pdf', reindexRequired: true }),
      ],
      page: 0,
      size: 100,
      totalElements: 2,
      totalPages: 1,
      last: true,
    });

    renderModal({ initialDocumentId: 'doc-ready' });
    const select = (await screen.findByLabelText('Document')) as HTMLSelectElement;
    expect(select.value).toBe('doc-ready');
    expect(screen.getByRole('link', { name: 'Reprocess' })).toHaveAttribute(
      'href',
      '/documents/doc-stale',
    );
    expect(
      screen.getByRole('option', { name: /stale\.pdf \(reindex required/i }),
    ).toBeDisabled();

    fireEvent.change(screen.getByLabelText(/Title/i), { target: { value: 'x'.repeat(201) } });
    fireEvent.click(screen.getByRole('button', { name: 'Create conversation' }));
    expect(screen.getByText('Title must not exceed 200 characters.')).toBeInTheDocument();
    expect(conversationApi.create).not.toHaveBeenCalled();
  });

  it('shows empty document warning and handles DOCUMENT_NOT_READY / DOCUMENT_REINDEX_REQUIRED', async () => {
    vi.mocked(documentApi.list).mockResolvedValue({
      content: [],
      page: 0,
      size: 100,
      totalElements: 0,
      totalPages: 0,
      last: true,
    });
    renderModal({ initialDocumentId: 'doc-x' });
    expect(
      await screen.findByText(/No ready documents are available for chat yet/i),
    ).toBeInTheDocument();

    vi.mocked(documentApi.list).mockResolvedValue({
      content: [makeDoc({ id: 'doc-1', originalFilename: 'guide.pdf' })],
      page: 0,
      size: 100,
      totalElements: 1,
      totalPages: 1,
      last: true,
    });
    vi.mocked(conversationApi.create)
      .mockRejectedValueOnce(
        new ApiError({
          status: 409,
          errorCode: 'DOCUMENT_NOT_READY',
          title: 'Conflict',
          detail: 'Not ready',
        }),
      )
      .mockRejectedValueOnce(
        new ApiError({
          status: 409,
          errorCode: 'DOCUMENT_REINDEX_REQUIRED',
          title: 'Conflict',
          detail: 'Reindex',
        }),
      );

    renderModal({ initialDocumentId: 'doc-1' });
    await screen.findAllByLabelText('Document');
    const createButtons = screen.getAllByRole('button', { name: 'Create conversation' });
    const latestCreate = createButtons[createButtons.length - 1];

    fireEvent.click(latestCreate);
    expect(
      await screen.findByText(/not ready for questioning yet/i),
    ).toBeInTheDocument();

    fireEvent.click(latestCreate);
    expect(
      await screen.findByText(/must be reprocessed with the active embedding profile/i),
    ).toBeInTheDocument();
  });
});
