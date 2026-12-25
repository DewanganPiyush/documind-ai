import { fireEvent, screen } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import * as dashboardApi from '../api/dashboardApi';
import { ApiError } from '../api/errors';
import { renderWithProviders } from '../test/testUtils';
import { DashboardPage } from './DashboardPage';

vi.mock('../api/dashboardApi');

const AUTH_STATE = {
  status: 'authenticated' as const,
  user: { id: 'u1', fullName: 'Jane Doe', email: 'jane@example.com', role: 'USER' as const },
};

describe('DashboardPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('renders loading skeleton then all five stats, scope labels, and recent conversation links', async () => {
    vi.mocked(dashboardApi.getSummary).mockResolvedValue({
      totalDocuments: 12,
      completedDocuments: 9,
      processingDocuments: 2,
      failedDocuments: 1,
      totalConversations: 7,
      recentConversations: [
        {
          id: 'c1',
          title: 'Leave policy questions',
          documentId: 'd1',
          documentName: 'handbook.pdf',
          updatedAt: '2026-12-25T17:55:00Z',
        },
        {
          id: 'c2',
          title: 'Cross-doc summary',
          documentId: null,
          documentName: null,
          updatedAt: '2026-12-25T17:50:00Z',
        },
      ],
    });

    renderWithProviders(<DashboardPage />, { authValue: AUTH_STATE });
    expect(screen.getByRole('status', { name: 'Loading dashboard' })).toBeInTheDocument();

    expect(await screen.findByText('12')).toBeInTheDocument();
    expect(screen.getByText('9')).toBeInTheDocument();
    expect(screen.getByText('2')).toBeInTheDocument();
    expect(screen.getByText('1')).toBeInTheDocument();
    expect(screen.getByText('7')).toBeInTheDocument();

    expect(screen.getByText('handbook.pdf')).toBeInTheDocument();
    expect(screen.getByText('All documents')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: /Leave policy questions/i })).toHaveAttribute(
      'href',
      '/chat/c1',
    );
    expect(screen.getByRole('link', { name: 'View all' })).toHaveAttribute(
      'href',
      '/conversations',
    );
    expect(screen.getByRole('link', { name: 'Upload PDF' })).toHaveAttribute(
      'href',
      '/documents/upload',
    );
  });

  it('renders onboarding empty state when totalDocuments is zero', async () => {
    vi.mocked(dashboardApi.getSummary).mockResolvedValue({
      totalDocuments: 0,
      completedDocuments: 0,
      processingDocuments: 0,
      failedDocuments: 0,
      totalConversations: 0,
      recentConversations: [],
    });

    renderWithProviders(<DashboardPage />, { authValue: AUTH_STATE });
    expect(await screen.findByRole('heading', { name: 'Upload your first PDF' })).toBeInTheDocument();
  });

  it('renders API error with traceId and supports retry', async () => {
    vi.mocked(dashboardApi.getSummary)
      .mockRejectedValueOnce(
        new ApiError({
          status: 500,
          errorCode: 'INTERNAL_ERROR',
          title: 'Server Error',
          detail: 'Database unavailable.',
          traceId: 'dash-trace-1',
        }),
      )
      .mockResolvedValueOnce({
        totalDocuments: 3,
        completedDocuments: 3,
        processingDocuments: 0,
        failedDocuments: 0,
        totalConversations: 1,
        recentConversations: [],
      });

    renderWithProviders(<DashboardPage />, { authValue: AUTH_STATE });
    expect(await screen.findByText('Database unavailable.')).toBeInTheDocument();
    expect(screen.getByText('dash-trace-1')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByText('No conversations yet. Start a chat to ask questions about your PDFs.')).toBeInTheDocument();
  });
});
