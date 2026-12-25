import { createContext } from 'react';

export type ToastVariant = 'info' | 'success' | 'warning' | 'error';

export interface ToastInput {
  readonly variant?: ToastVariant;
  readonly title: string;
  readonly message?: string;
  readonly durationMs?: number;
}

export interface ToastItem {
  readonly id: string;
  readonly variant: ToastVariant;
  readonly title: string;
  readonly message?: string;
}

export interface ToastContextValue {
  readonly showToast: (toast: ToastInput) => void;
  readonly dismissToast: (id: string) => void;
}

export const ToastContext = createContext<ToastContextValue | null>(null);
