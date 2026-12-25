import { FileText, Info } from 'lucide-react';
import { useCallback } from 'react';
import type { ChatMessage, CitationSource } from '../../types';
import { formatDateTime, formatPageRange } from '../../utils/format';
import { Badge } from '../ui';
import { SafeMarkdown } from './SafeMarkdown';

export interface MessageBubbleProps {
  readonly message: ChatMessage;
  readonly pending?: boolean;
  readonly selectedCitationIndex?: number | null;
  readonly onSelectCitation?: (messageId: string, source: CitationSource) => void;
}

export function MessageBubble({
  message,
  pending = false,
  selectedCitationIndex = null,
  onSelectCitation,
}: MessageBubbleProps) {
  const stableSelectSource = useCallback(
    (source: CitationSource) => {
      onSelectCitation?.(message.id, source);
    },
    [onSelectCitation, message.id],
  );
  const handleSelect = onSelectCitation ? stableSelectSource : undefined;

  if (message.role === 'USER') {
    return (
      <div className="flex justify-end">
        <div className="max-w-[85%] rounded-2xl rounded-br-sm bg-indigo-600 px-4 py-3 text-white shadow-sm sm:max-w-[75%]">
          <p className="whitespace-pre-wrap break-words text-sm leading-relaxed">
            {message.content}
          </p>
          <p className="mt-1.5 text-right text-[11px] text-indigo-100">
            {pending ? 'Sending…' : formatDateTime(message.createdAt)}
          </p>
        </div>
      </div>
    );
  }

  const isAbstention = message.answerFound === false;
  const sources = message.sources ?? [];

  if (isAbstention) {
    return (
      <div className="flex justify-start">
        <div className="w-full max-w-[90%] rounded-2xl rounded-bl-sm border border-amber-200 bg-amber-50/70 px-4 py-3.5 shadow-sm sm:max-w-[80%]">
          <div className="mb-2 flex items-center gap-2">
            <Info aria-hidden="true" className="size-4 shrink-0 text-amber-700" />
            <Badge variant="warning">Not found in your documents</Badge>
          </div>
          {/* Abstentions never receive interactive citation chips or sources. */}
          <SafeMarkdown content={message.content} />
          <p className="mt-2 text-[11px] text-slate-500">{formatDateTime(message.createdAt)}</p>
        </div>
      </div>
    );
  }

  return (
    <div className="flex justify-start">
      <div className="w-full max-w-[90%] rounded-2xl rounded-bl-sm border border-slate-200 bg-white px-4 py-3.5 shadow-sm sm:max-w-[80%]">
        <SafeMarkdown
          content={message.content}
          sources={sources}
          selectedCitationIndex={selectedCitationIndex}
          onSelectCitation={handleSelect}
        />

        {sources.length > 0 && (
          <div className="mt-3 border-t border-slate-100 pt-2.5">
            <p className="text-[11px] font-medium tracking-wide text-slate-500 uppercase">
              Sources
            </p>
            <ul className="mt-1.5 space-y-1">
              {sources.map((source) => {
                const isSelected = selectedCitationIndex === source.index;
                const pageLabel = formatPageRange(source.pageStart, source.pageEnd);
                const content = (
                  <>
                    <span
                      className={`inline-flex shrink-0 items-center rounded px-1.5 py-0.5 font-mono text-[11px] font-medium ${
                        isSelected
                          ? 'bg-indigo-600 text-white'
                          : 'bg-slate-100 text-slate-700'
                      }`}
                    >
                      [{source.index}]
                    </span>
                    <span className="flex min-w-0 flex-wrap items-center gap-1.5">
                      <FileText aria-hidden="true" className="size-3.5 shrink-0 text-slate-400" />
                      <span className="break-words font-medium text-slate-800">
                        {source.documentName}
                      </span>
                      <span className="text-slate-500">· {pageLabel}</span>
                    </span>
                  </>
                );

                return (
                  <li key={`${source.index}-${source.documentId}-${source.pageStart}`}>
                    {handleSelect ? (
                      <button
                        type="button"
                        onClick={() => handleSelect(source)}
                        aria-pressed={isSelected}
                        className={`flex w-full items-start gap-2 rounded-lg px-2 py-1 text-left text-xs transition-colors focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-indigo-600 ${
                          isSelected
                            ? 'bg-indigo-50 text-indigo-900'
                            : 'text-slate-600 hover:bg-slate-50'
                        }`}
                      >
                        {content}
                      </button>
                    ) : (
                      <span className="flex items-start gap-2 text-xs text-slate-600">
                        {content}
                      </span>
                    )}
                  </li>
                );
              })}
            </ul>
          </div>
        )}

        <p className="mt-2 text-[11px] text-slate-500">{formatDateTime(message.createdAt)}</p>
      </div>
    </div>
  );
}
