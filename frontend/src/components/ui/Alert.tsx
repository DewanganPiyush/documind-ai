import { AlertCircle, AlertTriangle, CheckCircle2, Info, X } from 'lucide-react';
import type { ReactNode } from 'react';

export type AlertVariant = 'info' | 'success' | 'warning' | 'error';

export interface AlertProps {
  readonly variant?: AlertVariant;
  readonly title?: string;
  readonly traceId?: string;
  readonly action?: ReactNode;
  readonly onDismiss?: () => void;
  readonly className?: string;
  readonly children: ReactNode;
}

const VARIANT_STYLES: Record<AlertVariant, { container: string; icon: string }> = {
  info: {
    container: 'border-sky-200 bg-sky-50 text-sky-900',
    icon: 'text-sky-600',
  },
  success: {
    container: 'border-emerald-200 bg-emerald-50 text-emerald-900',
    icon: 'text-emerald-600',
  },
  warning: {
    container: 'border-amber-200 bg-amber-50 text-amber-900',
    icon: 'text-amber-600',
  },
  error: {
    container: 'border-rose-200 bg-rose-50 text-rose-900',
    icon: 'text-rose-600',
  },
};

function renderIcon(variant: AlertVariant, className: string) {
  switch (variant) {
    case 'success':
      return <CheckCircle2 aria-hidden="true" className={`size-5 shrink-0 ${className}`} />;
    case 'warning':
      return <AlertTriangle aria-hidden="true" className={`size-5 shrink-0 ${className}`} />;
    case 'error':
      return <AlertCircle aria-hidden="true" className={`size-5 shrink-0 ${className}`} />;
    default:
      return <Info aria-hidden="true" className={`size-5 shrink-0 ${className}`} />;
  }
}

export function Alert({
  variant = 'info',
  title,
  traceId,
  action,
  onDismiss,
  className = '',
  children,
}: AlertProps) {
  const styles = VARIANT_STYLES[variant];
  const role = variant === 'error' || variant === 'warning' ? 'alert' : 'status';

  return (
    <div
      role={role}
      className={`flex items-start gap-3 rounded-lg border px-4 py-3 text-sm ${styles.container} ${className}`.trim()}
    >
      {renderIcon(variant, styles.icon)}
      <div className="min-w-0 flex-1">
        {title && <p className="font-semibold">{title}</p>}
        <div className={title ? 'mt-0.5' : undefined}>{children}</div>
        {traceId && (
          <p className="mt-1.5 text-xs opacity-80">
            Reference ID: <code className="font-mono">{traceId}</code>
          </p>
        )}
        {action && <div className="mt-2.5">{action}</div>}
      </div>
      {onDismiss && (
        <button
          type="button"
          onClick={onDismiss}
          aria-label="Dismiss notification"
          className="rounded p-0.5 opacity-70 transition-opacity hover:opacity-100 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-current"
        >
          <X aria-hidden="true" className="size-4" />
        </button>
      )}
    </div>
  );
}
