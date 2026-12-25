import { screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import App from './App';
import { renderWithProviders } from './test/testUtils';

describe('App route protection and navigation', () => {
  it('redirects unauthenticated users from / to /login', () => {
    renderWithProviders(<App />, {
      initialEntries: ['/'],
      authValue: { status: 'unauthenticated' },
    });
    expect(screen.getByRole('heading', { name: 'Sign in to DocuMind AI' })).toBeInTheDocument();
  });

  it('renders the dashboard shell route at / when authenticated', () => {
    renderWithProviders(<App />, {
      initialEntries: ['/'],
      authValue: {
        status: 'authenticated',
        user: { id: 'u1', fullName: 'Jane Doe', email: 'jane@example.com', role: 'USER' },
      },
    });
    expect(screen.getByRole('heading', { name: 'Dashboard' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Documents' })).toBeInTheDocument();
    expect(screen.getByText('Jane Doe')).toBeInTheDocument();
  });

  it('redirects authenticated users away from /login to /', () => {
    renderWithProviders(<App />, {
      initialEntries: ['/login'],
      authValue: {
        status: 'authenticated',
        user: { id: 'u1', fullName: 'Jane Doe', email: 'jane@example.com', role: 'USER' },
      },
    });
    expect(screen.getByRole('heading', { name: 'Dashboard' })).toBeInTheDocument();
  });

  it('renders the not-found page for unknown routes', () => {
    renderWithProviders(<App />, {
      initialEntries: ['/does-not-exist'],
      authValue: { status: 'unauthenticated' },
    });
    expect(screen.getByRole('heading', { name: 'Page not found' })).toBeInTheDocument();
  });
});
