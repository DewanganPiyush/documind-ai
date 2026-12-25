import { render, screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { NotFoundPage } from '../../pages/NotFoundPage';
import { renderWithProviders } from '../../test/testUtils';
import type { DocumentDetail } from '../../types';
import { validatePassword } from '../../utils/validation';
import { PasswordChecklist } from '../auth/PasswordChecklist';
import { DocumentDetailPanel } from './DocumentDetailPanel';
import { DocumentStatusBadge } from './DocumentStatusBadge';

const BASE_DOCUMENT: DocumentDetail = {
  id: 'd-1',
  originalFilename: 'employee-handbook.pdf',
  sizeBytes: 2048,
  status: 'COMPLETED',
  pageCount: 12,
  chunkCount: 34,
  embeddingModel: 'ollama:nomic-embed-text',
  reindexRequired: false,
  failureReason: null,
  processingAttempts: 1,
  processingStartedAt: '2026-12-26T00:01:00Z',
  processingCompletedAt: '2026-12-26T00:02:00Z',
  createdAt: '2026-12-26T00:00:00Z',
  updatedAt: '2026-12-26T00:02:00Z',
};

describe('DocumentStatusBadge', () => {
  it('renders all four document statuses and optional reindexRequired badge', () => {
    const { container, rerender } = render(<DocumentStatusBadge status="UPLOADED" />);
    expect(screen.getByText('Uploaded')).toBeInTheDocument();
    expect(screen.queryByText('Reindex required')).not.toBeInTheDocument();

    rerender(<DocumentStatusBadge status="PROCESSING" />);
    expect(screen.getByText('Processing')).toBeInTheDocument();
    expect(container.querySelector('.animate-spin')).toBeInTheDocument();

    rerender(<DocumentStatusBadge status="COMPLETED" reindexRequired={true} />);
    expect(screen.getByText('Completed')).toBeInTheDocument();
    expect(screen.getByText('Reindex required')).toBeInTheDocument();

    rerender(<DocumentStatusBadge status="FAILED" />);
    expect(screen.getByText('Failed')).toBeInTheDocument();
  });
});

describe('DocumentDetailPanel', () => {
  it('renders complete document metadata without error or reindex alerts', () => {
    render(<DocumentDetailPanel document={BASE_DOCUMENT} />);

    expect(screen.getByRole('heading', { name: 'employee-handbook.pdf' })).toBeInTheDocument();
    expect(screen.getByText('2.0 KB')).toBeInTheDocument();
    expect(screen.getByText('12')).toBeInTheDocument();
    expect(screen.getByText('34')).toBeInTheDocument();
    expect(screen.getByText('1')).toBeInTheDocument();
    expect(screen.getByText('ollama:nomic-embed-text')).toBeInTheDocument();
    expect(screen.queryByText('Processing failed')).not.toBeInTheDocument();
    expect(screen.queryByText('Reindexing required')).not.toBeInTheDocument();
  });

  it('renders FAILED alerts (specific and fallback), reindex warning, and null metadata fallbacks', () => {
    const failedWithReason: DocumentDetail = {
      ...BASE_DOCUMENT,
      status: 'FAILED',
      failureReason: 'Encrypted PDF cannot be processed.',
      pageCount: null,
      chunkCount: null,
      embeddingModel: null,
      processingStartedAt: null,
      processingCompletedAt: null,
      reindexRequired: true,
    };
    const { rerender } = render(<DocumentDetailPanel document={failedWithReason} />);

    expect(screen.getByText('Processing failed')).toBeInTheDocument();
    expect(screen.getByText('Encrypted PDF cannot be processed.')).toBeInTheDocument();
    expect(screen.getByText('Reindexing required')).toBeInTheDocument();
    expect(screen.getAllByText('—').length).toBeGreaterThanOrEqual(5);

    rerender(
      <DocumentDetailPanel
        document={{ ...failedWithReason, failureReason: null, reindexRequired: false }}
      />,
    );
    expect(
      screen.getByText('Document processing failed. You can try reprocessing it.'),
    ).toBeInTheDocument();
    expect(screen.queryByText('Reindexing required')).not.toBeInTheDocument();
  });
});

describe('PasswordChecklist', () => {
  it('shows unmet, met, and over-72-byte invalid states using real password validation', () => {
    const { rerender } = render(
      <PasswordChecklist id="pw-help" validation={validatePassword('abc')} />,
    );
    expect(screen.getByText('At least 8 characters').closest('li')).toHaveClass('text-slate-500');
    expect(screen.getByText('At least one letter').closest('li')).toHaveClass('text-emerald-700');
    expect(screen.getByText('At least one digit').closest('li')).toHaveClass('text-slate-500');
    expect(screen.getByText('At most 72 UTF-8 bytes (3/72)').closest('li')).toHaveClass('text-emerald-700');

    rerender(<PasswordChecklist validation={validatePassword('Str0ngPass!')} />);
    expect(screen.getByText('At least 8 characters').closest('li')).toHaveClass('text-emerald-700');
    expect(screen.getByText('At least one digit').closest('li')).toHaveClass('text-emerald-700');

    rerender(<PasswordChecklist validation={validatePassword('a1' + 'x'.repeat(71))} />);
    expect(screen.getByText('At most 72 UTF-8 bytes (73/72)').closest('li')).toHaveClass('text-rose-700');
  });
});

describe('NotFoundPage', () => {
  it('renders heading and dashboard link', () => {
    renderWithProviders(<NotFoundPage />);

    expect(screen.getByRole('heading', { name: 'Page not found' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Back to dashboard' })).toHaveAttribute('href', '/');
  });
});
