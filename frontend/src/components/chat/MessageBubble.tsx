import { FileText, Info } from 'lucide-react';
import type { ChatMessage } from '../../types';
import { formatDateTime, formatPageRange } from '../../utils/format';
import { Badge } from '../ui';
import { SafeMarkdown } from './SafeMarkdown';

export interface MessageBubbleProps {
  readonly message: ChatMessage;
  readonly pending?: boolean;
}

export function MessageBubble({ message, pending = false }: MessageBubbleProps) {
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
          <SafeMarkdown content={message.content} />
          <p className="mt-2 text-[11px] text-slate-500">{formatDateTime(message.createdAt)}</p>
        </div>
      </div>
    );
  }

  return (
    <div className="flex justify-start">
      <div className="w-full max-w-[90%] rounded-2xl rounded-bl-sm border border-slate-200 bg-white px-4 py-3.5 shadow-sm sm:max-w-[80%]">
        <SafeMarkdown content={message.content} />

        {sources.length > 0 && (
          <div className="mt-3 border-t border-slate-100 pt-2.5">
            <p className="text-[11px] font-medium tracking-wide text-slate-500 uppercase">
              Sources
            </p>
            <ul className="mt-1.5 space-y-1">
              {sources.map((source) => (
                <li
                  key={`${source.index}-${source.documentId}-${source.pageStart}`}
                  className="flex items-start gap-2 text-xs text-slate-600"
                >
                  <span className="inline-flex shrink-0 items-center rounded bg-slate-100 px-1.5 py-0.5 font-mono text-[11px] font-medium text-slate-700">
                    [{source.index}]
                  </span>
                  <span className="flex min-w-0 flex-wrap items-center gap-1.5">
                    <FileText aria-hidden="true" className="size-3.5 shrink-0 text-slate-400" />
                    <span className="break-words font-medium text-slate-800">
                      {source.documentName}
                    </span>
                    <span className="text-slate-500">
                      · {formatPageRange(source.pageStart, source.pageEnd)}
                    </span>
                  </span>
                </li>
              ))}
            </ul>
          </div>
        )}

        <p className="mt-2 text-[11px] text-slate-500">{formatDateTime(message.createdAt)}</p>
      </div>
    </div>
  );
}
