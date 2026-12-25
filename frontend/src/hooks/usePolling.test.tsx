import { act, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { DEFAULT_POLL_BACKOFF_MS, usePolling } from './usePolling';

interface PollingHarnessProps {
  readonly enabled: boolean;
  readonly poll: (signal: AbortSignal) => Promise<void>;
  readonly immediate?: boolean;
  readonly backoffMs?: readonly number[];
}

function PollingHarness({ enabled, poll, immediate, backoffMs }: PollingHarnessProps) {
  const result = usePolling({ enabled, poll, immediate, backoffMs });
  return (
    <div>
      <span data-testid="polling">{String(result.isPolling)}</span>
      <span data-testid="failures">{result.consecutiveFailures}</span>
      <span data-testid="warning">{String(result.hasFailureWarning)}</span>
      <button type="button" onClick={result.resetBackoff}>
        Reset
      </button>
    </div>
  );
}

describe('usePolling', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    Object.defineProperty(document, 'visibilityState', {
      configurable: true,
      value: 'visible',
    });
  });

  afterEach(() => {
    vi.useRealTimers();
    Object.defineProperty(document, 'visibilityState', {
      configurable: true,
      value: 'visible',
    });
  });

  it('executes with progressive backoff (2s -> 3s -> 5s -> 8s -> 10s cap) and stops when disabled', async () => {
    const poll = vi.fn(async () => {});
    const { rerender } = render(<PollingHarness enabled poll={poll} />);

    expect(DEFAULT_POLL_BACKOFF_MS).toEqual([2000, 3000, 5000, 8000, 10000]);
    expect(poll).toHaveBeenCalledTimes(0);

    for (let i = 0; i < 6; i++) {
      const delay = DEFAULT_POLL_BACKOFF_MS[Math.min(i, DEFAULT_POLL_BACKOFF_MS.length - 1)];
      await act(async () => {
        await vi.advanceTimersByTimeAsync(delay);
      });
      expect(poll).toHaveBeenCalledTimes(i + 1);
    }

    rerender(<PollingHarness enabled={false} poll={poll} />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(30_000);
    });
    expect(poll).toHaveBeenCalledTimes(6);
  });

  it('supports immediate execution, prevents overlapping calls, and aborts on unmount', async () => {
    let resolvePending: (() => void) | undefined;
    let receivedSignal: AbortSignal | undefined;

    const poll = vi.fn((signal: AbortSignal) => {
      receivedSignal = signal;
      return new Promise<void>((resolve) => {
        resolvePending = resolve;
      });
    });

    const { unmount } = render(<PollingHarness enabled poll={poll} immediate />);
    expect(poll).toHaveBeenCalledTimes(1);

    // Even after 20s, a slow in-flight request prevents scheduling another overlapping call.
    await act(async () => {
      await vi.advanceTimersByTimeAsync(20_000);
    });
    expect(poll).toHaveBeenCalledTimes(1);

    unmount();
    expect(receivedSignal?.aborted).toBe(true);
    resolvePending?.();
  });

  it('pauses when tab is hidden and resumes when visible again', async () => {
    const poll = vi.fn(async () => {});
    render(<PollingHarness enabled poll={poll} />);

    Object.defineProperty(document, 'visibilityState', { configurable: true, value: 'hidden' });
    act(() => {
      document.dispatchEvent(new Event('visibilitychange'));
    });

    await act(async () => {
      await vi.advanceTimersByTimeAsync(20_000);
    });
    expect(poll).toHaveBeenCalledTimes(0);

    Object.defineProperty(document, 'visibilityState', { configurable: true, value: 'visible' });
    await act(async () => {
      document.dispatchEvent(new Event('visibilitychange'));
      await Promise.resolve();
    });
    expect(poll).toHaveBeenCalledTimes(1);
  });

  it('flags warning after three consecutive failures and resets on success', async () => {
    const poll = vi
      .fn()
      .mockRejectedValueOnce(new Error('fail 1'))
      .mockRejectedValueOnce(new Error('fail 2'))
      .mockRejectedValueOnce(new Error('fail 3'))
      .mockResolvedValueOnce(undefined);

    render(<PollingHarness enabled poll={poll} backoffMs={[1000]} />);

    for (let i = 0; i < 3; i++) {
      await act(async () => {
        await vi.advanceTimersByTimeAsync(1000);
      });
    }
    expect(screen.getByTestId('failures')).toHaveTextContent('3');
    expect(screen.getByTestId('warning')).toHaveTextContent('true');

    await act(async () => {
      await vi.advanceTimersByTimeAsync(1000);
    });
    expect(screen.getByTestId('failures')).toHaveTextContent('0');
    expect(screen.getByTestId('warning')).toHaveTextContent('false');
  });
});
