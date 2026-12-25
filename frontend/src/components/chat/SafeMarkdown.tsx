import { Children, createContext, useContext, useMemo, type ReactNode } from 'react';
import Markdown, { type Components } from 'react-markdown';
import type { CitationSource } from '../../types';
import { buildCitationSourceMap, parseCitationSegments } from '../../utils/citations';
import { formatPageRange } from '../../utils/format';

/**
 * Explicit Markdown element allowlist (docs/architecture.md §8).
 * Raw HTML is never parsed (no rehype-raw), and links/images are excluded so untrusted
 * model or document output cannot render clickable phishing links or image beacons.
 */
export const SAFE_MARKDOWN_ALLOWED_ELEMENTS = [
  'p',
  'br',
  'strong',
  'em',
  'ul',
  'ol',
  'li',
  'code',
  'pre',
  'blockquote',
] as const;

/** Context keeps `components` reference-stable so toggling active citation never remounts chip DOM nodes. */
const SelectedCitationContext = createContext<number | null>(null);

function CitationChip({
  source,
  onSelectCitation,
}: {
  readonly source: CitationSource;
  readonly onSelectCitation: (source: CitationSource) => void;
}) {
  const selectedCitationIndex = useContext(SelectedCitationContext);
  const isSelected = selectedCitationIndex === source.index;
  const pageLabel = formatPageRange(source.pageStart, source.pageEnd);

  return (
    <button
      type="button"
      onClick={() => onSelectCitation(source)}
      aria-label={`View source ${source.index}: ${source.documentName}, ${pageLabel}`}
      aria-pressed={isSelected}
      className={`mx-0.5 inline-flex items-center rounded px-1.5 py-0.5 align-baseline font-mono text-[11px] font-medium transition-colors focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-indigo-600 ${
        isSelected
          ? 'bg-indigo-600 text-white shadow-xs'
          : 'bg-indigo-50 text-indigo-700 hover:bg-indigo-100'
      }`}
    >
      [{source.index}]
    </button>
  );
}

function renderTextWithCitations(
  children: ReactNode,
  sourceMap: ReadonlyMap<number, CitationSource>,
  onSelectCitation: ((source: CitationSource) => void) | undefined,
): ReactNode {
  if (sourceMap.size === 0 || !onSelectCitation) {
    return children;
  }

  return Children.toArray(children).map((child, childIndex) => {
    if (typeof child !== 'string') {
      return child;
    }

    const segments = parseCitationSegments(child, sourceMap);
    if (segments.length === 1 && segments[0].type === 'text') {
      return child;
    }

    return segments.map((segment, segIndex) => {
      if (segment.type === 'text') {
        return segment.value;
      }
      return (
        <CitationChip
          key={`citation-${childIndex}-${segIndex}-${segment.index}`}
          source={segment.source}
          onSelectCitation={onSelectCitation}
        />
      );
    });
  });
}

export interface SafeMarkdownProps {
  readonly content: string;
  readonly sources?: readonly CitationSource[] | null;
  readonly selectedCitationIndex?: number | null;
  readonly onSelectCitation?: (source: CitationSource) => void;
}

export function SafeMarkdown({
  content,
  sources,
  selectedCitationIndex = null,
  onSelectCitation,
}: SafeMarkdownProps) {
  const sourceMap = useMemo(() => buildCitationSourceMap(sources), [sources]);

  const components = useMemo<Components>(() => {
    const transform = (children: ReactNode) =>
      renderTextWithCitations(children, sourceMap, onSelectCitation);

    return {
      p: ({ children }) => <p className="mb-2 last:mb-0">{transform(children)}</p>,
      strong: ({ children }) => (
        <strong className="font-semibold text-slate-900">{transform(children)}</strong>
      ),
      em: ({ children }) => <em className="italic">{transform(children)}</em>,
      ul: ({ children }) => (
        <ul className="mb-2 list-disc space-y-1 pl-5 last:mb-0">{children}</ul>
      ),
      ol: ({ children }) => (
        <ol className="mb-2 list-decimal space-y-1 pl-5 last:mb-0">{children}</ol>
      ),
      li: ({ children }) => <li>{transform(children)}</li>,
      // Code elements never undergo citation chip transformation.
      code: ({ children }) => (
        <code className="rounded bg-slate-100 px-1 py-0.5 font-mono text-[0.85em] text-slate-900">
          {children}
        </code>
      ),
      pre: ({ children }) => (
        <pre className="mb-2 overflow-x-auto rounded-lg bg-slate-900 p-3 font-mono text-xs text-slate-100 last:mb-0">
          {children}
        </pre>
      ),
      blockquote: ({ children }) => (
        <blockquote className="mb-2 border-l-2 border-slate-300 pl-3 text-slate-600 italic last:mb-0">
          {transform(children)}
        </blockquote>
      ),
    };
  }, [sourceMap, onSelectCitation]);

  return (
    <SelectedCitationContext.Provider value={selectedCitationIndex}>
      <div className="break-words text-sm leading-relaxed text-slate-800">
        <Markdown
          allowedElements={[...SAFE_MARKDOWN_ALLOWED_ELEMENTS]}
          unwrapDisallowed
          components={components}
        >
          {content}
        </Markdown>
      </div>
    </SelectedCitationContext.Provider>
  );
}
