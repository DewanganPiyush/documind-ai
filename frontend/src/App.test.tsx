import { screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import App from './App';
import { renderWithProviders } from './test/testUtils';

describe('App route skeleton', () => {
  it('renders the dashboard shell route at /', () => {
    renderWithProviders(<App />, { initialEntries: ['/'] });
    expect(screen.getByRole('heading', { name: 'Dashboard' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Documents' })).toBeInTheDocument();
  });

  it('renders auth placeholder routes outside AppShell', () => {
    renderWithProviders(<App />, { initialEntries: ['/login'] });
    expect(screen.getByRole('heading', { name: 'Sign in' })).toBeInTheDocument();
    expect(screen.queryByRole('navigation', { name: 'Main navigation' })).not.toBeInTheDocument();
  });

  it('renders the not-found page for unknown routes', () => {
    renderWithProviders(<App />, { initialEntries: ['/does-not-exist'] });
    expect(screen.getByRole('heading', { name: 'Page not found' })).toBeInTheDocument();
  });
});
