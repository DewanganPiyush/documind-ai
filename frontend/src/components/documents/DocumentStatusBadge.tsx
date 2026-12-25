import { AlertTriangle, CheckCircle2, Clock, Loader2, XCircle } from 'lucide-react';
import type { DocumentStatus } from '../../types';
import { Badge, type BadgeVariant } from '../ui';

export interface DocumentStatusBadgeProps {
  readonly status: DocumentStatus;
  readonly reindexRequired?: boolean;
}

const STATUS_META: Record<
  DocumentStatus,
  { label: string; variant: BadgeVariant; icon: typeof Clock; spin?: boolean }
> = {
  UPLOADED: { label: 'Uploaded', variant: 'neutral', icon: Clock },
  PROCESSING: { label: 'Processing', variant: 'info', icon: Loader2, spin: true },
  COMPLETED: { label: 'Completed', variant: 'success', icon: CheckCircle2 },
  FAILED: { label: 'Failed', variant: 'danger', icon: XCircle },
};

export function DocumentStatusBadge({ status, reindexRequired = false }: DocumentStatusBadgeProps) {
  const meta = STATUS_META[status];
  const Icon = meta.icon;

  return (
    <span className="inline-flex flex-wrap items-center gap-1.5">
      <Badge variant={meta.variant}>
        <Icon
          aria-hidden="true"
          className={`size-3.5 shrink-0 ${meta.spin ? 'animate-spin' : ''}`.trim()}
        />
        <span>{meta.label}</span>
      </Badge>
      {reindexRequired && (
        <Badge variant="warning">
          <AlertTriangle aria-hidden="true" className="size-3.5 shrink-0" />
          <span>Reindex required</span>
        </Badge>
      )}
    </span>
  );
}
