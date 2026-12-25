import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { useState } from 'react';
import { describe, expect, it, vi } from 'vitest';
import { ChatComposer } from './ChatComposer';

function ControlledComposer({
  initialValue = '',
  onSubmit,
  disabled = false,
  submitting = false,
  externalError = null,
}: {
  initialValue?: string;
  onSubmit: (trimmed: string) => Promise<void> | void;
  disabled?: boolean;
  submitting?: boolean;
  externalError?: string | null;
}) {
  const [value, setValue] = useState(initialValue);
  return (
    <ChatComposer
      value={value}
      onChange={setValue}
      onSubmit={onSubmit}
      disabled={disabled}
      submitting={submitting}
      externalError={externalError}
    />
  );
}

describe('ChatComposer', () => {
  it('submits trimmed question on Enter and prevents default newline', async () => {
    const onSubmit = vi.fn();
    render(<ControlledComposer initialValue="  What is leave policy?  " onSubmit={onSubmit} />);

    const textarea = screen.getByLabelText('Ask a question about your documents');
    const event = new KeyboardEvent('keydown', { key: 'Enter', bubbles: true, cancelable: true });
    textarea.dispatchEvent(event);

    expect(event.defaultPrevented).toBe(true);
    await waitFor(() => {
      expect(onSubmit).toHaveBeenCalledWith('What is leave policy?');
    });
  });

  it('does not submit on Shift+Enter or during IME composition', () => {
    const onSubmit = vi.fn();
    render(<ControlledComposer initialValue="Valid question" onSubmit={onSubmit} />);

    const textarea = screen.getByLabelText('Ask a question about your documents');
    fireEvent.keyDown(textarea, { key: 'Enter', shiftKey: true });

    const composingEvent = new KeyboardEvent('keydown', {
      key: 'Enter',
      bubbles: true,
      cancelable: true,
    });
    Object.defineProperty(composingEvent, 'isComposing', { value: true });
    textarea.dispatchEvent(composingEvent);

    expect(composingEvent.defaultPrevented).toBe(false);
    expect(onSubmit).not.toHaveBeenCalled();
  });

  it('enforces 3-1000 trimmed character validation and clears local error on edit', async () => {
    const onSubmit = vi.fn();
    render(<ControlledComposer initialValue="  hi  " onSubmit={onSubmit} />);

    const textarea = screen.getByLabelText('Ask a question about your documents');
    fireEvent.click(screen.getByRole('button', { name: 'Send question' }));

    expect(screen.getByRole('alert')).toHaveTextContent('Question must be between 3 and 1000 characters.');
    expect(textarea).toHaveAttribute('aria-invalid', 'true');
    expect(onSubmit).not.toHaveBeenCalled();

    fireEvent.change(textarea, { target: { value: 'abc' } });
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Send question' }));
    await waitFor(() => {
      expect(onSubmit).toHaveBeenCalledWith('abc');
    });

    fireEvent.change(textarea, { target: { value: 'a'.repeat(1001) } });
    fireEvent.click(screen.getByRole('button', { name: 'Send question' }));
    expect(screen.getByRole('alert')).toHaveTextContent('Question must be between 3 and 1000 characters.');
    expect(onSubmit).toHaveBeenCalledTimes(1);
  });

  it('shows the character counter starting at 800 trimmed characters and marks >1000 as error', () => {
    const { rerender } = render(
      <ChatComposer value={'a'.repeat(799)} onChange={vi.fn()} onSubmit={vi.fn()} />,
    );
    expect(screen.queryByText(/\/ 1000/)).not.toBeInTheDocument();

    rerender(<ChatComposer value={'  ' + 'a'.repeat(800) + '  '} onChange={vi.fn()} onSubmit={vi.fn()} />);
    expect(screen.getByText('800 / 1000')).toHaveClass('text-slate-500');

    rerender(<ChatComposer value={'a'.repeat(1001)} onChange={vi.fn()} onSubmit={vi.fn()} />);
    expect(screen.getByText('1001 / 1000')).toHaveClass('text-rose-700');
  });

  it('guards against double submissions while an async send is in flight', async () => {
    let resolveSend!: () => void;
    const onSubmit = vi.fn(
      () =>
        new Promise<void>((resolve) => {
          resolveSend = resolve;
        }),
    );

    render(<ControlledComposer initialValue="How many days of leave?" onSubmit={onSubmit} />);
    const sendButton = screen.getByRole('button', { name: 'Send question' });
    const textarea = screen.getByLabelText('Ask a question about your documents');

    fireEvent.click(sendButton);
    fireEvent.click(sendButton);
    fireEvent.keyDown(textarea, { key: 'Enter' });
    expect(onSubmit).toHaveBeenCalledTimes(1);

    resolveSend();
    await waitFor(() => {
      fireEvent.click(sendButton);
      expect(onSubmit).toHaveBeenCalledTimes(2);
    });
  });

  it('renders externalError in an accessible alert linked via aria-describedby', () => {
    render(
      <ChatComposer
        value="Valid question"
        onChange={vi.fn()}
        onSubmit={vi.fn()}
        externalError="The AI provider timed out."
      />,
    );

    const alert = screen.getByRole('alert');
    const textarea = screen.getByLabelText('Ask a question about your documents');
    expect(alert).toHaveTextContent('The AI provider timed out.');
    expect(textarea).toHaveAttribute('aria-invalid', 'true');
    expect(textarea).toHaveAttribute('aria-describedby', alert.id);
  });
});
