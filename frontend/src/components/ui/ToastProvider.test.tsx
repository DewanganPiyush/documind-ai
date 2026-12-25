import { fireEvent, render, screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { useToast } from '../../hooks/useToast';
import { ToastProvider } from './ToastProvider';

function ToastTrigger() {
  const { showToast } = useToast();
  return (
    <button
      type="button"
      onClick={() =>
        showToast({ variant: 'success', title: 'Saved', message: 'Document queued.', durationMs: 0 })
      }
    >
      Trigger
    </button>
  );
}

describe('ToastProvider', () => {
  it('shows and dismisses live-region toast notifications', () => {
    render(
      <ToastProvider>
        <ToastTrigger />
      </ToastProvider>,
    );

    fireEvent.click(screen.getByRole('button', { name: 'Trigger' }));
    expect(screen.getByRole('status')).toHaveTextContent('Saved');
    expect(screen.getByText('Document queued.')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Dismiss notification' }));
    expect(screen.queryByText('Saved')).not.toBeInTheDocument();
  });
});
