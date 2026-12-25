import { useCallback, useEffect, useRef, useState } from 'react';
import { parseApiError } from '../api/errors';

/** Progressive polling backoff schedule: 2s -> 3s -> 5s -> 8s -> 10s (maximum). */
export const DEFAULT_POLL_BACKOFF_MS: readonly number[] = [2000, 3000, 5000, 8000, 10000];

export interface UsePollingOptions {
  readonly enabled: boolean;
  readonly poll: (signal: AbortSignal) => Promise<void>;
  readonly backoffMs?: readonly number[];
  readonly resetKey?: string | number;
  readonly failureWarningThreshold?: number;
  readonly immediate?: boolean;
}

export interface UsePollingResult {
  readonly isPolling: boolean;
  readonly consecutiveFailures: number;
  readonly hasFailureWarning: boolean;
  readonly resetBackoff: () => void;
}

/**
 * Single-flight polling hook using recursive `setTimeout` with progressive backoff,
 * tab-visibility pause/resume, AbortController cleanup, and StrictMode safety.
 */
export function usePolling({
  enabled,
  poll,
  backoffMs = DEFAULT_POLL_BACKOFF_MS,
  resetKey,
  failureWarningThreshold = 3,
  immediate = false,
}: UsePollingOptions): UsePollingResult {
  const pollRef = useRef(poll);
  const [consecutiveFailures, setConsecutiveFailures] = useState(0);
  const [manualReset, setManualReset] = useState(0);

  useEffect(() => {
    pollRef.current = poll;
  }, [poll]);

  const resetBackoff = useCallback(() => {
    setConsecutiveFailures(0);
    setManualReset((count) => count + 1);
  }, []);

  useEffect(() => {
    if (!enabled) {
      return;
    }

    const intervals = backoffMs.length > 0 ? backoffMs : DEFAULT_POLL_BACKOFF_MS;
    let cancelled = false;
    let inFlight = false;
    let stepIndex = 0;
    let timerId: ReturnType<typeof setTimeout> | null = null;
    let activeController: AbortController | null = null;

    const isDocumentHidden = () => document.visibilityState === 'hidden';

    const clearScheduled = () => {
      if (timerId !== null) {
        clearTimeout(timerId);
        timerId = null;
      }
    };

    const scheduleNext = () => {
      if (cancelled || isDocumentHidden()) {
        return;
      }
      clearScheduled();
      const delay = intervals[Math.min(stepIndex, intervals.length - 1)];
      timerId = setTimeout(() => {
        timerId = null;
        void runTick();
      }, delay);
    };

    const runTick = async () => {
      if (cancelled || inFlight || isDocumentHidden()) {
        return;
      }
      inFlight = true;
      const controller = new AbortController();
      activeController = controller;

      try {
        await pollRef.current(controller.signal);
        if (!cancelled) {
          setConsecutiveFailures(0);
          stepIndex = Math.min(stepIndex + 1, intervals.length - 1);
        }
      } catch (rawError: unknown) {
        const apiError = parseApiError(rawError);
        if (!cancelled && !apiError.isCanceled) {
          setConsecutiveFailures((count) => count + 1);
          stepIndex = Math.min(stepIndex + 1, intervals.length - 1);
        }
      } finally {
        if (activeController === controller) {
          activeController = null;
        }
        inFlight = false;
        if (!cancelled && !isDocumentHidden()) {
          scheduleNext();
        }
      }
    };

    const handleVisibilityChange = () => {
      if (cancelled) {
        return;
      }
      if (isDocumentHidden()) {
        clearScheduled();
        activeController?.abort();
        activeController = null;
      } else {
        stepIndex = 0;
        if (!inFlight) {
          void runTick();
        }
      }
    };

    document.addEventListener('visibilitychange', handleVisibilityChange);

    if (!isDocumentHidden()) {
      if (immediate) {
        void runTick();
      } else {
        scheduleNext();
      }
    }

    return () => {
      cancelled = true;
      clearScheduled();
      activeController?.abort();
      activeController = null;
      document.removeEventListener('visibilitychange', handleVisibilityChange);
    };
  }, [enabled, resetKey, manualReset, backoffMs, immediate]);

  return {
    isPolling: enabled,
    consecutiveFailures: enabled ? consecutiveFailures : 0,
    hasFailureWarning: enabled && consecutiveFailures >= failureWarningThreshold,
    resetBackoff,
  };
}
