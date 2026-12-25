import { Send } from 'lucide-react';
import { useId, useRef, useState, type FormEvent, type KeyboardEvent } from 'react';
import { MAX_QUESTION_LENGTH, validateQuestion } from '../../utils/validation';
import { Button } from '../ui';

export interface ChatComposerProps {
  readonly value: string;
  readonly onChange: (nextValue: string) => void;
  readonly onSubmit: (trimmedQuestion: string) => Promise<void> | void;
  readonly disabled?: boolean;
  readonly submitting?: boolean;
  readonly externalError?: string | null;
}

export function ChatComposer({
  value,
  onChange,
  onSubmit,
  disabled = false,
  submitting = false,
  externalError = null,
}: ChatComposerProps) {
  const textareaId = useId();
  const errorId = useId();
  const [localError, setLocalError] = useState<string | null>(null);
  const submittingRef = useRef(false);

  const trimmedLength = value.trim().length;
  const displayedError = localError ?? externalError;
  const isBusy = disabled || submitting;

  async function triggerSubmit() {
    if (isBusy || submittingRef.current) {
      return;
    }
    const validationError = validateQuestion(value);
    if (validationError) {
      setLocalError(validationError);
      return;
    }

    setLocalError(null);
    submittingRef.current = true;
    try {
      await onSubmit(value.trim());
    } finally {
      submittingRef.current = false;
    }
  }

  function handleFormSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    void triggerSubmit();
  }

  function handleKeyDown(event: KeyboardEvent<HTMLTextAreaElement>) {
    if (event.key === 'Enter' && !event.shiftKey && !event.nativeEvent.isComposing) {
      event.preventDefault();
      void triggerSubmit();
    }
  }

  return (
    <form
      onSubmit={handleFormSubmit}
      noValidate
      className="border-t border-slate-200 bg-white px-4 py-3 sm:px-6"
    >
      <label htmlFor={textareaId} className="sr-only">
        Ask a question about your documents
      </label>
      <div className="flex items-end gap-2">
        <textarea
          id={textareaId}
          rows={2}
          value={value}
          onChange={(e) => {
            onChange(e.target.value);
            if (localError) {
              setLocalError(null);
            }
          }}
          onKeyDown={handleKeyDown}
          disabled={isBusy}
          placeholder="Ask a question about your documents… (Enter to send, Shift+Enter for new line)"
          aria-invalid={Boolean(displayedError)}
          aria-describedby={displayedError ? errorId : undefined}
          className="block min-h-[2.75rem] flex-1 resize-y rounded-xl border border-slate-300 bg-white px-3.5 py-2.5 text-sm text-slate-900 shadow-sm placeholder:text-slate-400 focus:border-indigo-600 focus:outline-2 focus:outline-offset-0 focus:outline-indigo-600 disabled:bg-slate-100"
        />
        <Button type="submit" loading={submitting} disabled={isBusy} aria-label="Send question">
          <Send aria-hidden="true" className="size-4" />
          <span className="hidden sm:inline">Send</span>
        </Button>
      </div>
      <div className="mt-1.5 flex flex-wrap items-center justify-between gap-2 text-xs">
        {displayedError ? (
          <p id={errorId} role="alert" className="text-rose-700">
            {displayedError}
          </p>
        ) : (
          <span className="text-slate-400">3–{MAX_QUESTION_LENGTH} characters</span>
        )}
        {trimmedLength >= 800 && (
          <span
            className={trimmedLength > MAX_QUESTION_LENGTH ? 'font-medium text-rose-700' : 'text-slate-500'}
          >
            {trimmedLength} / {MAX_QUESTION_LENGTH}
          </span>
        )}
      </div>
    </form>
  );
}
