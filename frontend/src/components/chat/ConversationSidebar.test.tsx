import { fireEvent, render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import type { Conversation } from '../../types';
import { ConversationSidebar } from './ConversationSidebar';

const SAMPLE_CONVERSATIONS: Conversation[] = [
  {
    id: 'c-1',
    title: 'Leave Policy Q&A',
    documentId: 'd-1',
    documentName: 'handbook.pdf',
    createdAt: '2026-12-26T00:00:00Z',
    updatedAt: '2026-12-26T00:00:00Z',
  },
  {
    id: 'c-2',
    title: 'General Search',
    documentId: null,
    documentName: null,
    createdAt: '2026-12-25T00:00:00Z',
    updatedAt: '2026-12-25T00:00:00Z',
  },
];

function createProps(overrides: Partial<Parameters<typeof ConversationSidebar>[0]> = {}) {
  return {
    conversations: SAMPLE_CONVERSATIONS,
    activeConversationId: 'c-1',
    loading: false,
    loadingMore: false,
    hasMore: false,
    error: null,
    onRetry: vi.fn(),
    onLoadMore: vi.fn(),
    onNewConversation: vi.fn(),
    onSelectConversation: vi.fn(),
    onRequestDelete: vi.fn(),
    ...overrides,
  };
}

describe('ConversationSidebar', () => {
  it('marks the active conversation with aria-current and handles select/delete/new callbacks', () => {
    const props = createProps();
    render(<ConversationSidebar {...props} />);

    const activeBtn = screen.getByRole('button', { name: /^Leave Policy Q&A/i });
    const inactiveBtn = screen.getByRole('button', { name: /^General Search/i });

    expect(activeBtn).toHaveAttribute('aria-current', 'page');
    expect(inactiveBtn).not.toHaveAttribute('aria-current');
    expect(screen.getByText('handbook.pdf')).toBeInTheDocument();
    expect(screen.getByText('All documents')).toBeInTheDocument();

    fireEvent.click(inactiveBtn);
    expect(props.onSelectConversation).toHaveBeenCalledWith('c-2');

    fireEvent.click(screen.getByRole('button', { name: 'Delete conversation Leave Policy Q&A' }));
    expect(props.onRequestDelete).toHaveBeenCalledWith(SAMPLE_CONVERSATIONS[0]);
    expect(props.onSelectConversation).toHaveBeenCalledTimes(1);

    fireEvent.click(screen.getByRole('button', { name: 'New conversation' }));
    expect(props.onNewConversation).toHaveBeenCalledTimes(1);
  });

  it('renders loading state and hides Load more', () => {
    render(<ConversationSidebar {...createProps({ loading: true, hasMore: true })} />);

    expect(screen.getByText('Loading conversations…')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Load more' })).not.toBeInTheDocument();
  });

  it('renders empty state when there are no conversations', () => {
    render(<ConversationSidebar {...createProps({ conversations: [] })} />);

    expect(
      screen.getByText('No conversations yet. Start one to ask questions about your documents.'),
    ).toBeInTheDocument();
  });

  it('renders error alert with Retry button and hides Load more', () => {
    const props = createProps({ error: 'Failed to load conversations.', hasMore: true });
    render(<ConversationSidebar {...props} />);

    expect(screen.getByRole('alert')).toHaveTextContent('Failed to load conversations.');
    expect(screen.queryByRole('button', { name: 'Load more' })).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(props.onRetry).toHaveBeenCalledTimes(1);
  });

  it('renders Load more button for pagination and shows disabled state while loadingMore', () => {
    const props = createProps({ hasMore: true, loadingMore: false });
    const { rerender } = render(<ConversationSidebar {...props} />);

    const loadMoreBtn = screen.getByRole('button', { name: 'Load more' });
    fireEvent.click(loadMoreBtn);
    expect(props.onLoadMore).toHaveBeenCalledTimes(1);

    rerender(<ConversationSidebar {...props} loadingMore={true} />);
    expect(screen.getByRole('button', { name: 'Load more' })).toBeDisabled();
  });
});
