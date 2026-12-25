import { fireEvent, render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import type { CitationSource } from '../../types';
import { SafeMarkdown } from './SafeMarkdown';

const sourceOne: CitationSource = {
  index: 1,
  documentId: 'doc-1',
  documentName: 'handbook.pdf',
  pageStart: 6,
  pageEnd: 6,
  similarity: 0.91,
  snippet: 'Annual leave entitlement is 24 days.',
};

const sourceTwo: CitationSource = {
  index: 2,
  documentId: 'doc-2',
  documentName: 'benefits.pdf',
  pageStart: 3,
  pageEnd: 4,
  similarity: 0.85,
  snippet: 'Unused leave carries forward up to 5 days.',
};

const sourceFive: CitationSource = {
  index: 5,
  documentId: 'doc-5',
  documentName: 'security.pdf',
  pageStart: 12,
  pageEnd: 12,
  similarity: 0.82,
  snippet: 'Rotate access keys every 90 days.',
};

function assertNoUnsafeElementsOrAttributes(container: HTMLElement): void {
  expect(container.querySelector('script')).toBeNull();
  expect(container.querySelector('img')).toBeNull();
  expect(container.querySelector('a')).toBeNull();
  expect(container.querySelector('svg')).toBeNull();
  expect(container.querySelector('iframe')).toBeNull();
  expect(container.querySelector('object')).toBeNull();
  expect(container.querySelector('embed')).toBeNull();
  expect(container.querySelector('[src]')).toBeNull();
  expect(container.querySelector('[href]')).toBeNull();

  for (const el of container.querySelectorAll('*')) {
    for (const attr of el.attributes) {
      expect(attr.name.toLowerCase()).not.toMatch(/^on/);
      expect(attr.name.toLowerCase()).not.toBe('style');
    }
  }
}

describe('SafeMarkdown', () => {
  it('renders normal permitted Markdown safely (headings unwrapped, paragraphs, bold, italic, lists, quotes, code)', () => {
    const markdown = [
      '# Leave Policy Summary',
      '',
      'Employees get **24 days** and *5 carry-forward days* [1].',
      '',
      '- Step one',
      '- Step two',
      '',
      '1. First approval',
      '2. Second approval',
      '',
      '> Policy excerpt',
      '',
      'Use `ExpensePortal` for claims:',
      '',
      '```',
      'POST /claims',
      '```',
    ].join('\n');

    const { container } = render(<SafeMarkdown content={markdown} />);
    // Headings are intentionally unwrapped under the strict allowlist (docs/architecture.md §8).
    expect(container.querySelector('h1')).toBeNull();
    expect(container.textContent).toContain('Leave Policy Summary');
    expect(screen.getByText('24 days').tagName).toBe('STRONG');
    expect(screen.getByText('5 carry-forward days').tagName).toBe('EM');
    expect(screen.getByText('Step one').tagName).toBe('LI');
    expect(screen.getByText('First approval').closest('ol')).toBeInTheDocument();
    expect(screen.getByText('Policy excerpt').closest('blockquote')).toBeInTheDocument();
    expect(screen.getByText('ExpensePortal').tagName).toBe('CODE');
    expect(container.querySelector('pre')).toHaveTextContent('POST /claims');
    assertNoUnsafeElementsOrAttributes(container);
  });

  it('blocks raw <script> markup and renders it as inert text', () => {
    const { container } = render(
      <SafeMarkdown content="Before <script>window.__xss = 1; alert(1)</script> after" />,
    );
    assertNoUnsafeElementsOrAttributes(container);
    expect(container.textContent).toContain('<script>window.__xss = 1; alert(1)</script>');
  });

  it('blocks <img> elements with onerror/onload handlers', () => {
    const { container } = render(
      <SafeMarkdown
        content={'<img src="x" onerror="alert(1)" />\n\n<img src="https://evil.example/p.png" onload="alert(2)">'}
      />,
    );
    assertNoUnsafeElementsOrAttributes(container);
    expect(container.textContent).toContain('<img src="x" onerror="alert(1)" />');
  });

  it('blocks javascript: and external Markdown links (including mixed case)', () => {
    const { container } = render(
      <SafeMarkdown
        content="Click [js lower](javascript:alert(1)), [js mixed](JaVaScRiPt:alert(2)), or [phish](https://evil.example/login)."
      />,
    );
    assertNoUnsafeElementsOrAttributes(container);
    expect(container.textContent).toContain('js lower');
    expect(container.textContent).toContain('js mixed');
    expect(container.textContent).toContain('phish');
  });

  it('blocks remote image URLs that could act as tracking beacons', () => {
    const { container } = render(
      <SafeMarkdown content="Beacon ![tracker](https://evil.example/pixel.gif?q=secret)" />,
    );
    assertNoUnsafeElementsOrAttributes(container);
    expect(container.textContent).toContain('Beacon');
  });

  it('blocks HTML containing event-handler attributes and active tags', () => {
    const attack = [
      '<div onmouseover="alert(1)">Hover trap</div>',
      '<svg onload="alert(2)"></svg>',
      '<iframe src="https://evil.example"></iframe>',
      '<a href="javascript:alert(3)" onclick="alert(4)">Click</a>',
    ].join('\n\n');

    const { container } = render(<SafeMarkdown content={attack} />);
    assertNoUnsafeElementsOrAttributes(container);
    expect(container.textContent).toContain('<div onmouseover="alert(1)">Hover trap</div>');
  });

  it('neutralizes malicious markup inside assistant content while keeping valid citation chips interactive', () => {
    const onSelectCitation = vi.fn();
    const content =
      'Annual leave is **24 days** [1]. <script>alert(1)</script> ![x](https://evil.example/?q=secret) [unknown 9] [9]';

    const { container } = render(
      <SafeMarkdown
        content={content}
        sources={[sourceOne]}
        selectedCitationIndex={null}
        onSelectCitation={onSelectCitation}
      />,
    );

    assertNoUnsafeElementsOrAttributes(container);
    const chip = screen.getByRole('button', { name: 'View source 1: handbook.pdf, Page 6' });
    expect(chip).toHaveAttribute('aria-pressed', 'false');
    fireEvent.click(chip);
    expect(onSelectCitation).toHaveBeenCalledWith(sourceOne);
    expect(screen.queryByRole('button', { name: /source 9/i })).not.toBeInTheDocument();
    expect(container.textContent).toContain('[9]');
  });

  it('renders interactive chips for comma groups, adjacent, and non-contiguous indexes with aria-pressed', () => {
    const onSelectCitation = vi.fn();
    render(
      <SafeMarkdown
        content="Leave policy [1, 2] and key rotation [5]. Unknown [9] stays plain."
        sources={[sourceOne, sourceTwo, sourceFive]}
        selectedCitationIndex={2}
        onSelectCitation={onSelectCitation}
      />,
    );

    const chip1 = screen.getByRole('button', { name: 'View source 1: handbook.pdf, Page 6' });
    const chip2 = screen.getByRole('button', { name: 'View source 2: benefits.pdf, Pages 3–4' });
    const chip5 = screen.getByRole('button', { name: 'View source 5: security.pdf, Page 12' });

    expect(chip1).toHaveAttribute('aria-pressed', 'false');
    expect(chip2).toHaveAttribute('aria-pressed', 'true');
    expect(chip5).toHaveAttribute('aria-pressed', 'false');

    fireEvent.click(chip5);
    expect(onSelectCitation).toHaveBeenCalledWith(sourceFive);
    expect(screen.queryByRole('button', { name: /source 9/i })).not.toBeInTheDocument();
  });

  it('never transforms citation-like markers inside inline code or fenced code blocks', () => {
    const onSelectCitation = vi.fn();
    const content = [
      'Literal inline `[1]` and prose [1].',
      '',
      '```txt',
      'Example code [1] and [2]',
      '```',
    ].join('\n');

    render(
      <SafeMarkdown
        content={content}
        sources={[sourceOne, sourceTwo]}
        onSelectCitation={onSelectCitation}
      />,
    );

    const buttons = screen.getAllByRole('button');
    expect(buttons).toHaveLength(1);
    expect(buttons[0]).toHaveAccessibleName('View source 1: handbook.pdf, Page 6');
  });

  it('renders zero citation buttons when sources are empty or omitted', () => {
    render(
      <SafeMarkdown
        content="Answer referencing [1] and [2]."
        sources={[]}
        onSelectCitation={vi.fn()}
      />,
    );
    expect(screen.queryAllByRole('button')).toHaveLength(0);
  });
});
