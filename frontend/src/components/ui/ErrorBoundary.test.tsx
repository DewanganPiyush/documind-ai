import { render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { ErrorBoundary } from './ErrorBoundary';

function ExplodingChild(): never {
  throw new Error('boom');
}

describe('ErrorBoundary', () => {
  it('renders safe fallback when a child throws during render', () => {
    const consoleSpy = vi.spyOn(console, 'error').mockImplementation(() => {});
    try {
      render(
        <ErrorBoundary>
          <ExplodingChild />
        </ErrorBoundary>,
      );
      expect(screen.getByRole('heading', { name: 'Something went wrong' })).toBeInTheDocument();
      expect(screen.queryByText('boom')).not.toBeInTheDocument();
    } finally {
      consoleSpy.mockRestore();
    }
  });
});
