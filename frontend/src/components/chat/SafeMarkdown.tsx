import Markdown, { type Components } from 'react-markdown';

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

const SAFE_COMPONENTS: Components = {
  p: ({ children }) => <p className="mb-2 last:mb-0">{children}</p>,
  strong: ({ children }) => <strong className="font-semibold text-slate-900">{children}</strong>,
  em: ({ children }) => <em className="italic">{children}</em>,
  ul: ({ children }) => <ul className="mb-2 list-disc space-y-1 pl-5 last:mb-0">{children}</ul>,
  ol: ({ children }) => <ol className="mb-2 list-decimal space-y-1 pl-5 last:mb-0">{children}</ol>,
  li: ({ children }) => <li>{children}</li>,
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
      {children}
    </blockquote>
  ),
};

export interface SafeMarkdownProps {
  readonly content: string;
}

export function SafeMarkdown({ content }: SafeMarkdownProps) {
  return (
    <div className="break-words text-sm leading-relaxed text-slate-800">
      <Markdown
        allowedElements={[...SAFE_MARKDOWN_ALLOWED_ELEMENTS]}
        unwrapDisallowed
        components={SAFE_COMPONENTS}
      >
        {content}
      </Markdown>
    </div>
  );
}
