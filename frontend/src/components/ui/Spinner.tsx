import { Loader2 } from 'lucide-react';

export interface SpinnerProps {
  readonly label?: string;
  readonly size?: 'sm' | 'md' | 'lg';
  readonly className?: string;
}

const SIZE_CLASSES: Record<NonNullable<SpinnerProps['size']>, string> = {
  sm: 'size-4',
  md: 'size-5',
  lg: 'size-8',
};

export function Spinner({ label = 'Loading…', size = 'md', className = '' }: SpinnerProps) {
  return (
    <span role="status" aria-live="polite" className={`inline-flex items-center gap-2 ${className}`.trim()}>
      <Loader2 aria-hidden="true" className={`animate-spin text-indigo-600 ${SIZE_CLASSES[size]}`} />
      <span className="sr-only">{label}</span>
    </span>
  );
}
