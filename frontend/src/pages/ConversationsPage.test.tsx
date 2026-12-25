import { fireEvent, screen, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import * as conversationApi from '../api/conversationApi';
import { ApiError } from '../api/errors';
import { renderWithProviders } from '../test/testUtils';
import { ConversationsPage } from './ConversationsPage';

vi.mock('../api/conversationApi');

describe('ConversationsPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('renders paginated conversations, supports opening, deleting, and paging', async () => {
    vi.mocked(conversationApi.list).mockResolvedValue({
      content: [
        {
          id: 'c1',
          title: 'Leave Questions',
          documentId: 'd1',
          documentName: 'handbook.pdf',
          createdAt: '2026-12-25T10:00:00Z',
          updatedAt: '2026-12-25T12:00:00Z',
        },
        {
          id: 'c2',
          title: 'All Docs Chat',
          documentId: null,
          documentName: null,
          createdAt: '2026-12-25T09:00:00Z',
          updatedAt: '2026-12-25T11:00:00Z',
        },
      ],
      page: 0,
      size: 20,
      totalElements: 25,
      totalPages: 2,
      last: false,
    });
    vi.mocked(conversationApi.remove).mockResolvedValue(undefined);

    renderWithProviders(<ConversationsPage />);
    expect(await screen.findByText('Leave Questions')).toBeInTheDocument();
    expect(screen.getByText('handbook.pdf')).toBeInTheDocument();
    expect(screen.getByText('All documents')).toBeInTheDocument();
    expect(screen.getAllByRole('link', { name: 'Open' })[0]).toHaveAttribute('href', '/chat/c1');

    fireEvent.click(screen.getByRole('button', { name: 'Next' }));
    await waitFor(() =>
      expect(conversationApi.list).toHaveBeenLastCalledWith(1, 20, expect.any(AbortSignal)),
    );

    fireEvent.click(screen.getByRole('button', { name: 'Delete conversation Leave Questions' }));
    fireEvent.click(screen.getByRole('button', { name: 'Delete conversation' }));
    expect(await screen.findByText('Conversation deleted')).toBeInTheDocument();
    expect(conversationApi.remove).toHaveBeenCalledWith('c1');
  });

  it('renders empty state and handles API error with retry', async () => {
    vi.mocked(conversationApi.list)
      .mockRejectedValueOnce(
        new ApiError({
          status: 500,
          errorCode: 'INTERNAL_ERROR',
          title: 'Server Error',
          detail: 'Failed to load.',
          traceId: 'conv-trace-1',
        }),
      )
      .mockResolvedValueOnce({
        content: [],
        page: 0,
        size: 20,
        totalElements: 0,
        totalPages: 0,
        last: true,
      });

    renderWithProviders(<ConversationsPage />);
    expect(await screen.findByText('Failed to load.')).toBeInTheDocument();
    expect(screen.getByText('conv-trace-1')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByRole('heading', { name: 'No conversations yet' })).toBeInTheDocument();
  });
});
