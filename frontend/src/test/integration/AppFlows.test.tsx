import { fireEvent, screen, within } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import * as conversationApi from '../../api/conversationApi';
import * as dashboardApi from '../../api/dashboardApi';
import * as documentApi from '../../api/documentApi';
import App from '../../App';
import type { ChatMessage, Conversation, DocumentDetail } from '../../types';
import { renderWithProviders } from '../testUtils';

vi.mock('../../api/conversationApi');
vi.mock('../../api/dashboardApi');
vi.mock('../../api/documentApi');

const authenticatedUser = {
  id: 'u-1',
  fullName: 'Jane Doe',
  email: 'jane@example.com',
  role: 'USER' as const,
};

const authValue = {
  status: 'authenticated' as const,
  user: authenticatedUser,
};

const conv1: Conversation = {
  id: 'conv-1',
  title: 'Policy Q&A',
  documentId: null,
  documentName: null,
  createdAt: '2026-12-26T00:00:00Z',
  updatedAt: '2026-12-26T00:05:00Z',
};

const conv2: Conversation = {
  id: 'conv-2',
  title: 'Security Review',
  documentId: 'doc-2',
  documentName: 'security-policy.pdf',
  createdAt: '2026-12-26T00:01:00Z',
  updatedAt: '2026-12-26T00:06:00Z',
};

const docDetail2: DocumentDetail = {
  id: 'doc-2',
  originalFilename: 'security-policy.pdf',
  sizeBytes: 102400,
  status: 'COMPLETED',
  pageCount: 15,
  chunkCount: 42,
  embeddingModel: 'nomic-embed-text:latest (768)',
  reindexRequired: false,
  processingAttempts: 1,
  processingStartedAt: '2026-12-25T23:55:00Z',
  processingCompletedAt: '2026-12-25T23:56:00Z',
  failureReason: null,
  createdAt: '2026-12-25T23:54:00Z',
  updatedAt: '2026-12-25T23:56:00Z',
};

function makeMessage(overrides: Partial<ChatMessage>): ChatMessage {
  return {
    id: 'msg-1',
    role: 'USER',
    content: 'Default question?',
    answerFound: null,
    sources: null,
    createdAt: '2026-12-26T00:05:00Z',
    ...overrides,
  };
}

describe('AppFlows integration journeys', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    vi.mocked(dashboardApi.getSummary).mockResolvedValue({
      totalDocuments: 2,
      completedDocuments: 2,
      processingDocuments: 0,
      failedDocuments: 0,
      totalConversations: 2,
      recentConversations: [],
    });
    vi.mocked(documentApi.list).mockResolvedValue({
      content: [],
      page: 0,
      size: 100,
      totalElements: 0,
      totalPages: 0,
      last: true,
    });
    vi.mocked(conversationApi.list).mockResolvedValue({
      content: [conv1, conv2],
      page: 0,
      size: 20,
      totalElements: 2,
      totalPages: 1,
      last: true,
    });
  });

  it('Journey A: creates a conversation, receives non-contiguous citations, inspects sources, and navigates to document detail', async () => {
    const newConv: Conversation = {
      id: 'conv-new',
      title: 'New Conversation',
      documentId: null,
      documentName: null,
      createdAt: '2026-12-26T00:10:00Z',
      updatedAt: '2026-12-26T00:10:00Z',
    };
    vi.mocked(conversationApi.create).mockResolvedValue(newConv);
    vi.mocked(conversationApi.getDetail).mockResolvedValue(newConv);
    vi.mocked(conversationApi.getMessages).mockResolvedValue({
      content: [],
      page: 0,
      size: 50,
      totalElements: 0,
      totalPages: 0,
      last: true,
    });
    vi.mocked(conversationApi.askQuestion).mockResolvedValue({
      userMessage: makeMessage({ id: 'u-1', content: 'Summarize leave and encryption rules.' }),
      assistantMessage: makeMessage({
        id: 'a-1',
        role: 'ASSISTANT',
        content: 'Leave is 24 days [2]. Laptops require disk encryption [5].',
        answerFound: true,
        sources: [
          {
            index: 2,
            documentId: 'doc-1',
            documentName: 'employee-handbook.pdf',
            pageStart: 6,
            pageEnd: 6,
            similarity: 0.91,
            snippet: 'Full-time staff receive 24 days of paid leave.',
          },
          {
            index: 5,
            documentId: 'doc-2',
            documentName: 'security-policy.pdf',
            pageStart: 10,
            pageEnd: 11,
            similarity: 0.84,
            snippet: 'Full-disk encryption is mandatory on company laptops.',
          },
        ],
      }),
    });
    vi.mocked(documentApi.getDetail).mockResolvedValue(docDetail2);

    renderWithProviders(<App />, { initialEntries: ['/chat'], authValue });

    expect(
      await screen.findByRole('heading', { name: 'Start a conversation' }, { timeout: 5000 }),
    ).toBeInTheDocument();
    fireEvent.click(screen.getAllByRole('button', { name: 'New conversation' })[0]);
    const modal = screen.getByRole('dialog', { name: 'New conversation' });
    fireEvent.click(within(modal).getByRole('button', { name: 'Create conversation' }));

    const composer = await screen.findByLabelText('Ask a question about your documents');
    fireEvent.change(composer, { target: { value: 'Summarize leave and encryption rules.' } });
    fireEvent.click(screen.getByRole('button', { name: 'Send question' }));

    const chip2 = await screen.findByRole('button', {
      name: 'View source 2: employee-handbook.pdf, Page 6',
    });
    const chip5 = screen.getByRole('button', {
      name: 'View source 5: security-policy.pdf, Pages 10–11',
    });

    fireEvent.click(chip2);
    const panel = screen.getByRole('heading', { name: 'Citation details' }).closest('aside')!;
    expect(within(panel).getByText('employee-handbook.pdf')).toBeInTheDocument();
    expect(within(panel).getByText('Page 6')).toBeInTheDocument();
    expect(within(panel).getByText('91%')).toBeInTheDocument();
    expect(within(panel).getByText('Full-time staff receive 24 days of paid leave.')).toBeInTheDocument();

    fireEvent.click(chip5);
    expect(within(panel).getByText('security-policy.pdf')).toBeInTheDocument();
    expect(within(panel).getByText('Pages 10–11')).toBeInTheDocument();
    expect(within(panel).getByText('84%')).toBeInTheDocument();
    expect(
      within(panel).getByText('Full-disk encryption is mandatory on company laptops.'),
    ).toBeInTheDocument();

    fireEvent.click(within(panel).getByRole('link', { name: /View document details/i }));
    expect(await screen.findByRole('heading', { name: 'security-policy.pdf' })).toBeInTheDocument();
    expect(screen.getByText('42')).toBeInTheDocument();
  });

  it('Journey B: abstained answer renders abstention UI with zero citation chips or CitationPanel', async () => {
    vi.mocked(conversationApi.getDetail).mockResolvedValue(conv1);
    vi.mocked(conversationApi.getMessages).mockResolvedValue({
      content: [],
      page: 0,
      size: 50,
      totalElements: 0,
      totalPages: 0,
      last: true,
    });
    vi.mocked(conversationApi.askQuestion).mockResolvedValue({
      userMessage: makeMessage({ id: 'u-abs', content: 'What is our Mars office address?' }),
      assistantMessage: makeMessage({
        id: 'a-abs',
        role: 'ASSISTANT',
        content: 'I could not find enough information in your documents to answer this question.',
        answerFound: false,
        sources: [],
      }),
    });

    renderWithProviders(<App />, { initialEntries: ['/chat/conv-1'], authValue });
    const composer = await screen.findByLabelText('Ask a question about your documents');
    fireEvent.change(composer, { target: { value: 'What is our Mars office address?' } });
    fireEvent.click(screen.getByRole('button', { name: 'Send question' }));

    expect(await screen.findByText('Not found in your documents')).toBeInTheDocument();
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /View source/i })).not.toBeInTheDocument();
    expect(screen.queryByRole('heading', { name: 'Citation details' })).not.toBeInTheDocument();
  });

  it('Journey C: malicious assistant Markdown renders safely while valid citation chips remain interactive', async () => {
    vi.mocked(conversationApi.getDetail).mockResolvedValue(conv1);
    vi.mocked(conversationApi.getMessages).mockResolvedValue({
      content: [
        makeMessage({ id: 'u-sec', content: 'Check safety.' }),
        makeMessage({
          id: 'a-sec',
          role: 'ASSISTANT',
          content: [
            'Trusted note [1]. Unknown [9].',
            '<script>alert(1)</script>',
            '<img src="x" onerror="alert(2)" />',
            '<div onmouseover="alert(3)">hover</div>',
            '[bad](javascript:alert(4))',
            '![beacon](https://evil.example/?q=secret)',
          ].join('\n\n'),
          answerFound: true,
          sources: [
            {
              index: 1,
              documentId: 'doc-2',
              documentName: 'security-policy.pdf',
              pageStart: 1,
              pageEnd: 1,
              similarity: 0.9,
              snippet: 'Safety snippet.',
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

    renderWithProviders(<App />, { initialEntries: ['/chat/conv-1'], authValue });
    const chip = await screen.findByRole('button', {
      name: 'View source 1: security-policy.pdf, Page 1',
    });

    const log = screen.getByRole('log', { name: 'Conversation messages' });
    expect(log.querySelector('script')).toBeNull();
    expect(log.querySelector('img')).toBeNull();
    expect(log.querySelector('a')).toBeNull();
    expect(log.querySelector('[src]')).toBeNull();
    for (const el of log.querySelectorAll('*')) {
      for (const attr of el.attributes) {
        expect(attr.name.toLowerCase()).not.toMatch(/^on/);
      }
    }
    expect(log.textContent).toContain('[9]');
    expect(screen.queryByRole('button', { name: /source 9/i })).not.toBeInTheDocument();

    fireEvent.click(chip);
    expect(screen.getByRole('heading', { name: 'Citation details' })).toBeInTheDocument();
  });

  it('Journey D: mobile drawer navigation, citation panel open/close, and Escape focus restoration', async () => {
    vi.mocked(conversationApi.getDetail).mockImplementation(async (id) =>
      id === 'conv-2' ? conv2 : conv1,
    );
    vi.mocked(conversationApi.getMessages).mockImplementation(async (id) => ({
      content:
        id === 'conv-2'
          ? [
              makeMessage({ id: 'u-2', content: 'Key rotation?' }),
              makeMessage({
                id: 'a-2',
                role: 'ASSISTANT',
                content: 'Rotate keys every 90 days [1].',
                answerFound: true,
                sources: [
                  {
                    index: 1,
                    documentId: 'doc-2',
                    documentName: 'security-policy.pdf',
                    pageStart: 4,
                    pageEnd: 4,
                    similarity: 0.89,
                    snippet: 'Keys expire every 90 days.',
                  },
                ],
              }),
            ]
          : [],
      page: 0,
      size: 50,
      totalElements: id === 'conv-2' ? 2 : 0,
      totalPages: 1,
      last: true,
    }));

    renderWithProviders(<App />, { initialEntries: ['/chat/conv-1'], authValue });
    await screen.findByRole('heading', { name: 'Policy Q&A' });

    // Open mobile drawer and dismiss with Escape -> focus returns to toggle.
    const openDrawer = screen.getByRole('button', { name: 'Open conversations drawer' });
    openDrawer.focus();
    fireEvent.click(openDrawer);
    expect(screen.getByRole('dialog', { name: 'Conversations' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Close conversations drawer' })).toHaveFocus();

    fireEvent.keyDown(window, { key: 'Escape' });
    expect(screen.queryByRole('dialog', { name: 'Conversations' })).not.toBeInTheDocument();
    expect(openDrawer).toHaveFocus();

    // Reopen drawer and navigate to conv-2.
    fireEvent.click(openDrawer);
    const drawer = screen.getByRole('dialog', { name: 'Conversations' });
    fireEvent.click(within(drawer).getByRole('button', { name: /^Security Review/i }));
    expect(await screen.findByRole('heading', { name: 'Security Review' })).toBeInTheDocument();
    expect(screen.queryByRole('dialog', { name: 'Conversations' })).not.toBeInTheDocument();

    // Open citation chip -> focuses close button; Escape closes and restores focus.
    const chip = await screen.findByRole('button', {
      name: 'View source 1: security-policy.pdf, Page 4',
    });
    chip.focus();
    fireEvent.click(chip);
    expect(screen.getByRole('button', { name: 'Close citation panel' })).toHaveFocus();

    fireEvent.keyDown(window, { key: 'Escape' });
    expect(screen.queryByRole('heading', { name: 'Citation details' })).not.toBeInTheDocument();
    expect(chip).toHaveFocus();

    // Reopen and close via Close button.
    fireEvent.click(chip);
    fireEvent.click(screen.getByRole('button', { name: 'Close citation panel' }));
    expect(screen.queryByRole('heading', { name: 'Citation details' })).not.toBeInTheDocument();
    expect(chip).toHaveFocus();
  });
});
