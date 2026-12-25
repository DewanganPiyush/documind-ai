import { screen } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import * as dashboardApi from './api/dashboardApi';
import App from './App';
import { renderWithProviders } from './test/testUtils';

vi.mock('./api/dashboardApi');

describe('App route protection and navigation', () => {
  beforeEach(() => {
    vi.mocked(dashboardApi.getSummary).mockResolvedValue({
      totalDocuments: 0,
      completedDocuments: 0,
      processingDocuments: 0,
      failedDocuments: 0,
      totalConversations: 0,
      recentConversations: [],
    });
  });

  it('redirects unauthenticated users from / to /login', () => {
    renderWithProviders(<App />, {
      initialEntries: ['/'],
      authValue: { status: 'unauthenticated' },
    });
    expect(screen.getByRole('heading', { name: 'Sign in to DocuMind AI' })).toBeInTheDocument();
  });

  it('renders the dashboard shell route at / when authenticated', async () => {
    renderWithProviders(<App />, {
      initialEntries: ['/'],
      authValue: {
        status: 'authenticated',
        user: { id: 'u1', fullName: 'Jane Doe', email: 'jane@example.com', role: 'USER' },
      },
    });
    expect(await screen.findByRole('heading', { name: 'Dashboard' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Documents' })).toBeInTheDocument();
    expect(screen.getByText('Jane Doe')).toBeInTheDocument();
  });

  it('redirects authenticated users away from /login to /', async () => {
    renderWithProviders(<App />, {
      initialEntries: ['/login'],
      authValue: {
        status: 'authenticated',
        user: { id: 'u1', fullName: 'Jane Doe', email: 'jane@example.com', role: 'USER' },
      },
    });
    expect(await screen.findByRole('heading', { name: 'Dashboard' })).toBeInTheDocument();
  });

  it('renders the not-found page for unknown routes', () => {
    renderWithProviders(<App />, {
      initialEntries: ['/does-not-exist'],
      authValue: { status: 'unauthenticated' },
    });
    expect(screen.getByRole('heading', { name: 'Page not found' })).toBeInTheDocument();
  });
});
