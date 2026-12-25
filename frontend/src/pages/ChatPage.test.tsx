import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import * as conversationApi from '../api/conversationApi';
import * as documentApi from '../api/documentApi';
import { ApiError } from '../api/errors';
import { ToastProvider } from '../components/ui';
import type { ChatMessage, Conversation } from '../types';
import { ChatPage } from './ChatPage';

vi.mock('../api/conversationApi');
vi.mock('../api/documentApi');

function makeConversation(overrides: Partial<Conversation> = {}): Conversation {
  return {
    id: 'conv-1',
    title: 'New Conversation',
    documentId: 'doc-1',
    documentName: 'handbook.pdf',
    createdAt: '2026-12-26T00:00:00Z',
    updatedAt: '2026-12-26T00:00:00Z',
    ...overrides,
  };
}

function makeMessage(overrides: Partial<ChatMessage>): ChatMessage {
  return {
    id: 'm1',
    role: 'USER',
    content: 'What is the leave policy?',
    answerFound: null,
    sources: null,
    createdAt: '2026-12-26T00:01:00Z',
    ...overrides,
  };
}

function renderChat(initialEntry = '/chat') {
  return render(
    <MemoryRouter initialEntries={[initialEntry]}>
      <ToastProvider>
        <Routes>
          <Route path="/chat" element={<ChatPage />} />
          <Route path="/chat/:conversationId" element={<ChatPage />} />
        </Routes>
      </ToastProvider>
    </MemoryRouter>,
  );
}

describe('ChatPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    vi.mocked(conversationApi.list).mockResolvedValue({
      content: [makeConversation()],
      page: 0,
      size: 20,
      totalElements: 1,
      totalPages: 1,
      last: true,
    });
    vi.mocked(documentApi.list).mockResolvedValue({
      content: [],
      page: 0,
      size: 100,
      totalElements: 0,
      totalPages: 0,
      last: true,
    });
  });

  it('renders empty state at /chat and supports opening mobile conversations drawer', async () => {
    renderChat('/chat');
    expect(await screen.findByRole('heading', { name: 'Start a conversation' })).toBeInTheDocument();

    const openDrawerBtn = screen.getByRole('button', { name: 'Open conversations drawer' });
    fireEvent.click(openDrawerBtn);
    expect(screen.getByRole('dialog', { name: 'Conversations' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Close conversations drawer' })).toHaveFocus();
    fireEvent.keyDown(window, { key: 'Escape' });
    expect(screen.queryByRole('dialog', { name: 'Conversations' })).not.toBeInTheDocument();
    expect(openDrawerBtn).toHaveFocus();
  });

  it('sends a question with single-flight lock, shows loading, renders interactive citations, and refreshes auto-title', async () => {
    let finishAsk: (() => void) | undefined;
    vi.mocked(conversationApi.getDetail)
      .mockResolvedValueOnce(makeConversation({ title: 'New Conversation' }))
      .mockResolvedValueOnce(makeConversation({ title: 'What is the leave policy?' }));
    vi.mocked(conversationApi.getMessages).mockResolvedValue({
      content: [],
      page: 0,
      size: 50,
      totalElements: 0,
      totalPages: 0,
      last: true,
    });
    vi.mocked(conversationApi.askQuestion).mockImplementation(
      () =>
        new Promise((resolve) => {
          finishAsk = () =>
            resolve({
              userMessage: makeMessage({ id: 'u-1', content: 'What is the leave policy?' }),
              assistantMessage: makeMessage({
                id: 'a-1',
                role: 'ASSISTANT',
                content: 'Employees receive **24 days** per year [1].',
                answerFound: true,
                sources: [
                  {
                    index: 1,
                    documentId: 'doc-1',
                    documentName: 'handbook.pdf',
                    pageStart: 6,
                    pageEnd: 6,
                    similarity: 0.88,
                    snippet: 'Annual leave: 24 days.',
                  },
                ],
              }),
            });
        }),
    );

    renderChat('/chat/conv-1');
    await screen.findByRole('heading', { name: 'Ask your first question' });

    const composer = screen.getByLabelText('Ask a question about your documents');
    fireEvent.change(composer, { target: { value: 'What is the leave policy?' } });
    fireEvent.click(screen.getByRole('button', { name: 'Send question' }));
    // Second rapid click is blocked by single-flight guard.
    fireEvent.click(screen.getByRole('button', { name: 'Send question' }));

    expect(conversationApi.askQuestion).toHaveBeenCalledTimes(1);
    expect(
      screen.getByText('Searching documents and generating cited answer…'),
    ).toBeInTheDocument();

    finishAsk?.();
    expect(await screen.findByText('24 days')).toBeInTheDocument();
    const chip = screen.getByRole('button', { name: 'View source 1: handbook.pdf, Page 6' });
    fireEvent.click(chip);
    expect(screen.getByRole('heading', { name: 'Citation details' })).toBeInTheDocument();
    expect(screen.getByText('Annual leave: 24 days.')).toBeInTheDocument();
    expect(screen.getByText('88%')).toBeInTheDocument();
    await waitFor(() =>
      expect(
        screen.getByRole('heading', { name: 'What is the leave policy?' }),
      ).toBeInTheDocument(),
    );
  });

  it('renders abstention distinctly from errors with zero citation chips or CitationPanel', async () => {
    vi.mocked(conversationApi.getDetail).mockResolvedValue(makeConversation({ title: 'Off topic' }));
    vi.mocked(conversationApi.getMessages).mockResolvedValue({
      content: [
        makeMessage({ id: 'u1', content: 'What is the capital of France?' }),
        makeMessage({
          id: 'a1',
          role: 'ASSISTANT',
          content: 'I could not find this in your documents [1].',
          answerFound: false,
          sources: [
            {
              index: 1,
              documentId: 'doc-1',
              documentName: 'handbook.pdf',
              pageStart: 1,
              pageEnd: 1,
              similarity: 0.4,
              snippet: 'Should not appear for abstention.',
            },
          ],
        }),
      ],
      page: 0,
      size: 50,
      totalElements: 2,
      totalPages: 1,
      last: true,
    });

    renderChat('/chat/conv-1');
    expect(await screen.findByText('Not found in your documents')).toBeInTheDocument();
    expect(screen.getByText('I could not find this in your documents [1].')).toBeInTheDocument();
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /View source/i })).not.toBeInTheDocument();
    expect(screen.queryByRole('heading', { name: 'Citation details' })).not.toBeInTheDocument();
    expect(screen.queryByText('Should not appear for abstention.')).not.toBeInTheDocument();
  });

  it('preserves draft on 503, 504, and reloads history on 409 conflict', async () => {
    vi.mocked(conversationApi.getDetail).mockResolvedValue(makeConversation({ title: 'Chat' }));
    vi.mocked(conversationApi.getMessages).mockResolvedValue({
      content: [],
      page: 0,
      size: 50,
      totalElements: 0,
      totalPages: 0,
      last: true,
    });
    vi.mocked(conversationApi.askQuestion)
      .mockRejectedValueOnce(
        new ApiError({
          status: 504,
          errorCode: 'AI_PROVIDER_TIMEOUT',
          title: 'Gateway Timeout',
          detail: 'Timeout',
        }),
      )
      .mockRejectedValueOnce(
        new ApiError({
          status: 503,
          errorCode: 'AI_PROVIDER_UNAVAILABLE',
          title: 'Service Unavailable',
          detail: 'Unavailable',
        }),
      )
      .mockRejectedValueOnce(
        new ApiError({
          status: 409,
          errorCode: 'CONVERSATION_CONFLICT',
          title: 'Conflict',
          detail: 'Conflict',
        }),
      );

    renderChat('/chat/conv-1');
    await screen.findByRole('heading', { name: 'Ask your first question' });

    const composer = screen.getByLabelText('Ask a question about your documents');
    fireEvent.change(composer, { target: { value: 'My draft question' } });

    // 504 timeout preserves draft
    fireEvent.click(screen.getByRole('button', { name: 'Send question' }));
    expect(
      await screen.findByText(/AI provider timed out while generating a response/i),
    ).toBeInTheDocument();
    expect(composer).toHaveValue('My draft question');

    // 503 unavailable preserves draft
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(
      await screen.findByText(/AI provider is temporarily unavailable/i),
    ).toBeInTheDocument();
    expect(composer).toHaveValue('My draft question');

    // 409 conflict reloads history and preserves draft
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(
      await screen.findByText(/Another message was processed in this conversation concurrently/i),
    ).toBeInTheDocument();
    expect(conversationApi.getMessages).toHaveBeenCalledTimes(2);
    expect(composer).toHaveValue('My draft question');
  });

  it('reloads history on ambiguous network error and recovers persisted pair without re-POSTing', async () => {
    vi.mocked(conversationApi.getDetail).mockResolvedValue(makeConversation({ title: 'Chat' }));
    vi.mocked(conversationApi.getMessages)
      .mockResolvedValueOnce({
        content: [],
        page: 0,
        size: 50,
        totalElements: 0,
        totalPages: 0,
        last: true,
      })
      .mockResolvedValueOnce({
        content: [
          makeMessage({ id: 'u-saved', content: 'Recovered question?' }),
          makeMessage({
            id: 'a-saved',
            role: 'ASSISTANT',
            content: 'Saved answer [1].',
            answerFound: true,
            sources: [],
          }),
        ],
        page: 0,
        size: 50,
        totalElements: 2,
        totalPages: 1,
        last: true,
      });
    vi.mocked(conversationApi.askQuestion).mockRejectedValueOnce(
      new ApiError({
        status: null,
        errorCode: 'NETWORK_ERROR',
        title: 'Network Error',
        detail: 'Disconnected',
        isNetworkError: true,
      }),
    );

    renderChat('/chat/conv-1');
    await screen.findByRole('heading', { name: 'Ask your first question' });

    fireEvent.change(screen.getByLabelText('Ask a question about your documents'), {
      target: { value: 'Recovered question?' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Send question' }));

    expect(
      await screen.findByText(/your question and answer were saved and loaded below/i),
    ).toBeInTheDocument();
    expect(screen.getByText('Saved answer [1].')).toBeInTheDocument();
    expect(conversationApi.askQuestion).toHaveBeenCalledTimes(1);
    expect(screen.getByLabelText('Ask a question about your documents')).toHaveValue('');
  });

  it('deletes active conversation with confirmation and returns to /chat', async () => {
    vi.mocked(conversationApi.getDetail).mockResolvedValue(makeConversation({ title: 'Delete Me' }));
    vi.mocked(conversationApi.getMessages).mockResolvedValue({
      content: [],
      page: 0,
      size: 50,
      totalElements: 0,
      totalPages: 0,
      last: true,
    });
    vi.mocked(conversationApi.remove).mockResolvedValue(undefined);

    renderChat('/chat/conv-1');
    await screen.findByRole('heading', { name: 'Delete Me' });

    fireEvent.click(screen.getByRole('button', { name: 'Delete active conversation' }));
    fireEvent.click(screen.getByRole('button', { name: 'Delete conversation' }));

    await waitFor(() =>
      expect(screen.getByRole('heading', { name: 'Start a conversation' })).toBeInTheDocument(),
    );
    expect(conversationApi.remove).toHaveBeenCalledWith('conv-1');
  });
});
