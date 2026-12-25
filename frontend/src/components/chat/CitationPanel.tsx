import { ExternalLink, FileText, X } from 'lucide-react';
import { useEffect, useId, useRef } from 'react';
import { Link } from 'react-router';
import type { CitationSource } from '../../types';
import { formatPageRange, formatSimilarityPercent } from '../../utils/format';

export interface CitationPanelProps {
  readonly source: CitationSource | null;
  readonly sources?: readonly CitationSource[];
  readonly onSelectSource?: (source: CitationSource) => void;
  readonly onClose: () => void;
}

/**
 * Single responsive citation detail inspector:
 * renders as a right-hand side panel on desktop (lg+) and an overlay drawer on smaller screens.
 * Displays strictly server-supplied CitationSource fields as escaped plain React text nodes.
 */
export function CitationPanel({
  source,
  sources = [],
  onSelectSource,
  onClose,
}: CitationPanelProps) {
  const titleId = useId();
  const closeButtonRef = useRef<HTMLButtonElement>(null);
  const onCloseRef = useRef(onClose);

  useEffect(() => {
    onCloseRef.current = onClose;
  }, [onClose]);

  const isOpen = source !== null;

  useEffect(() => {
    if (!isOpen) {
      return;
    }

    const previousFocus =
      document.activeElement instanceof HTMLElement ? document.activeElement : null;
    closeButtonRef.current?.focus();

    const handleKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        event.preventDefault();
        onCloseRef.current();
      }
    };
    window.addEventListener('keydown', handleKeyDown);

    return () => {
      window.removeEventListener('keydown', handleKeyDown);
      if (previousFocus && previousFocus.isConnected) {
        previousFocus.focus();
      }
    };
  }, [isOpen]);

  if (!source) {
    return null;
  }

  const pageLabel = formatPageRange(source.pageStart, source.pageEnd);
  const hasFiniteSimilarity = Number.isFinite(source.similarity);

  return (
    <>
      {/* Mobile / tablet backdrop */}
      <div
        aria-hidden="true"
        className="fixed inset-0 z-30 bg-slate-900/50 lg:hidden"
        onClick={onClose}
      />

      <aside
        aria-labelledby={titleId}
        className="fixed inset-y-0 right-0 z-40 flex w-full max-w-sm flex-col border-l border-slate-200 bg-white shadow-xl lg:static lg:z-auto lg:w-80 lg:max-w-none lg:shrink-0 lg:shadow-none xl:w-96"
      >
        <div className="flex h-14 shrink-0 items-center justify-between gap-2 border-b border-slate-200 px-4">
          <div className="flex min-w-0 items-center gap-2">
            <h2 id={titleId} className="truncate text-sm font-semibold text-slate-900">
              Citation details
            </h2>
            <span className="inline-flex shrink-0 items-center rounded bg-indigo-100 px-1.5 py-0.5 font-mono text-xs font-medium text-indigo-800">
              [{source.index}]
            </span>
          </div>
          <button
            ref={closeButtonRef}
            type="button"
            onClick={onClose}
            aria-label="Close citation panel"
            className="rounded-lg p-1.5 text-slate-500 transition-colors hover:bg-slate-100 hover:text-slate-900 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600"
          >
            <X aria-hidden="true" className="size-4" />
          </button>
        </div>

        {sources.length > 1 && onSelectSource && (
          <div className="border-b border-slate-100 px-4 py-2.5">
            <p className="mb-1.5 text-[11px] font-medium tracking-wide text-slate-500 uppercase">
              Cited in this answer
            </p>
            <div className="flex flex-wrap gap-1.5">
              {sources.map((item) => {
                const active = item.index === source.index;
                return (
                  <button
                    key={`${item.index}-${item.documentId}-${item.pageStart}`}
                    type="button"
                    onClick={() => onSelectSource(item)}
                    aria-label={`Select source ${item.index}: ${item.documentName}, ${formatPageRange(item.pageStart, item.pageEnd)}`}
                    aria-pressed={active}
                    className={`inline-flex items-center rounded px-2 py-1 font-mono text-xs font-medium transition-colors focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-indigo-600 ${
                      active
                        ? 'bg-indigo-600 text-white'
                        : 'bg-slate-100 text-slate-700 hover:bg-slate-200'
                    }`}
                  >
                    [{item.index}]
                  </button>
                );
              })}
            </div>
          </div>
        )}

        <div className="flex-1 space-y-5 overflow-y-auto p-4">
          <div className="flex items-start gap-2.5">
            <span className="flex size-8 shrink-0 items-center justify-center rounded-lg bg-indigo-50 text-indigo-600">
              <FileText aria-hidden="true" className="size-4" />
            </span>
            <div className="min-w-0">
              <p className="text-[11px] font-medium tracking-wide text-slate-500 uppercase">
                Document
              </p>
              <p className="mt-0.5 break-words text-sm font-semibold text-slate-900">
                {source.documentName}
              </p>
            </div>
          </div>

          <dl className="grid grid-cols-2 gap-3 rounded-lg border border-slate-200 bg-slate-50 p-3">
            <div>
              <dt className="text-[11px] font-medium tracking-wide text-slate-500 uppercase">
                Reference
              </dt>
              <dd className="mt-0.5 text-sm font-medium text-slate-900">{pageLabel}</dd>
            </div>
            {hasFiniteSimilarity && (
              <div>
                <dt className="text-[11px] font-medium tracking-wide text-slate-500 uppercase">
                  Similarity
                </dt>
                <dd className="mt-0.5 text-sm font-medium text-slate-900">
                  {formatSimilarityPercent(source.similarity)}
                </dd>
              </div>
            )}
          </dl>

          <div>
            <p className="text-[11px] font-medium tracking-wide text-slate-500 uppercase">
              Retrieved excerpt
            </p>
            <blockquote className="mt-1.5 whitespace-pre-wrap break-words rounded-lg border border-slate-200 border-l-2 border-l-indigo-500 bg-slate-50/70 p-3 text-xs leading-relaxed text-slate-700">
              {source.snippet}
            </blockquote>
          </div>

          <div className="pt-1">
            <Link
              to={`/documents/${encodeURIComponent(source.documentId)}`}
              className="inline-flex w-full items-center justify-center gap-2 rounded-lg border border-slate-300 bg-white px-3.5 py-2 text-sm font-medium text-slate-700 shadow-sm transition-colors hover:bg-slate-50 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600"
            >
              <ExternalLink aria-hidden="true" className="size-4" />
              View document details
            </Link>
          </div>
        </div>
      </aside>
    </>
  );
}
