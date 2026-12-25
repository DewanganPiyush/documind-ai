import { fireEvent, render, screen } from '@testing-library/react';
import { useState } from 'react';
import { MemoryRouter } from 'react-router';
import { describe, expect, it, vi } from 'vitest';
import type { CitationSource } from '../../types';
import { CitationPanel } from './CitationPanel';

const sourceOne: CitationSource = {
  index: 2,
  documentId: 'doc-uuid-2',
  documentName: 'employee-handbook.pdf',
  pageStart: 6,
  pageEnd: 6,
  similarity: 0.91,
  snippet: 'Employees receive 24 days of paid annual leave.',
};

const sourceTwo: CitationSource = {
  index: 5,
  documentId: 'doc-uuid-5',
  documentName: 'security-policy.pdf',
  pageStart: 10,
  pageEnd: 11,
  similarity: 0.84,
  snippet: 'All laptops must use full-disk encryption.',
};

function renderPanel(props: Parameters<typeof CitationPanel>[0]) {
  return render(
    <MemoryRouter>
      <CitationPanel {...props} />
    </MemoryRouter>,
  );
}

describe('CitationPanel', () => {
  it('renders nothing when source is null', () => {
    const { container } = renderPanel({ source: null, onClose: vi.fn() });
    expect(container.firstChild).toBeNull();
  });

  it('displays exact backend fields for single-page and multi-page sources with document link', () => {
    const { rerender } = renderPanel({ source: sourceOne, onClose: vi.fn() });

    expect(screen.getByRole('heading', { name: 'Citation details' })).toBeInTheDocument();
    expect(screen.getByText('[2]')).toBeInTheDocument();
    expect(screen.getByText('employee-handbook.pdf')).toBeInTheDocument();
    expect(screen.getByText('Page 6')).toBeInTheDocument();
    expect(screen.getByText('91%')).toBeInTheDocument();
    expect(screen.getByText(sourceOne.snippet)).toBeInTheDocument();
    expect(screen.getByRole('link', { name: /View document details/i })).toHaveAttribute(
      'href',
      '/documents/doc-uuid-2',
    );
    expect(screen.queryByRole('button', { name: /download|preview/i })).not.toBeInTheDocument();

    rerender(
      <MemoryRouter>
        <CitationPanel source={sourceTwo} onClose={vi.fn()} />
      </MemoryRouter>,
    );
    expect(screen.getByText('Pages 10–11')).toBeInTheDocument();
    expect(screen.getByText('84%')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: /View document details/i })).toHaveAttribute(
      'href',
      '/documents/doc-uuid-5',
    );
  });

  it('renders HTML-like content in snippet and documentName strictly as plain text', () => {
    const { container } = renderPanel({
      source: {
        ...sourceOne,
        documentName: '<img src=x onerror=alert(1)>.pdf',
        snippet: '<script>alert(1)</script> literal excerpt',
      },
      onClose: vi.fn(),
    });

    expect(container.querySelector('script')).toBeNull();
    expect(container.querySelector('img')).toBeNull();
    expect(screen.getByText('<img src=x onerror=alert(1)>.pdf')).toBeInTheDocument();
    expect(screen.getByText('<script>alert(1)</script> literal excerpt')).toBeInTheDocument();
  });

  it('hides similarity row when similarity is non-finite', () => {
    renderPanel({
      source: { ...sourceOne, similarity: Number.NaN },
      onClose: vi.fn(),
    });
    expect(screen.queryByText('Similarity')).not.toBeInTheDocument();
  });

  it('switches between multiple cited sources and invokes onClose on button click or Escape', () => {
    const onSelectSource = vi.fn();
    const onClose = vi.fn();
    renderPanel({
      source: sourceOne,
      sources: [sourceOne, sourceTwo],
      onSelectSource,
      onClose,
    });

    fireEvent.click(screen.getByRole('button', { name: /Select source 5: security-policy\.pdf/i }));
    expect(onSelectSource).toHaveBeenCalledWith(sourceTwo);

    fireEvent.click(screen.getByRole('button', { name: 'Close citation panel' }));
    expect(onClose).toHaveBeenCalledTimes(1);

    fireEvent.keyDown(window, { key: 'Escape' });
    expect(onClose).toHaveBeenCalledTimes(2);
  });

  it('moves focus to close button on open and restores focus to trigger on close', () => {
    function Harness() {
      const [selected, setSelected] = useState<CitationSource | null>(null);
      return (
        <MemoryRouter>
          <button type="button" onClick={() => setSelected(sourceOne)}>
            Open citation
          </button>
          <CitationPanel source={selected} onClose={() => setSelected(null)} />
        </MemoryRouter>
      );
    }

    render(<Harness />);
    const trigger = screen.getByRole('button', { name: 'Open citation' });
    trigger.focus();
    fireEvent.click(trigger);

    expect(screen.getByRole('button', { name: 'Close citation panel' })).toHaveFocus();

    fireEvent.keyDown(window, { key: 'Escape' });
    expect(screen.queryByRole('heading', { name: 'Citation details' })).not.toBeInTheDocument();
    expect(trigger).toHaveFocus();
  });
});
