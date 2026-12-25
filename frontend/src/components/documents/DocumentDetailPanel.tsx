import { FileText } from 'lucide-react';
import type { DocumentDetail } from '../../types';
import { formatBytes, formatDateTime } from '../../utils/format';
import { Alert, Card, CardContent } from '../ui';
import { DocumentStatusBadge } from './DocumentStatusBadge';

export interface DocumentDetailPanelProps {
  readonly document: DocumentDetail;
}

export function DocumentDetailPanel({ document }: DocumentDetailPanelProps) {
  return (
    <Card>
      <CardContent className="space-y-6">
        <div className="flex flex-wrap items-start justify-between gap-4 border-b border-slate-100 pb-5">
          <div className="flex min-w-0 items-start gap-3">
            <span className="flex size-10 shrink-0 items-center justify-center rounded-lg bg-indigo-50 text-indigo-600">
              <FileText aria-hidden="true" className="size-5" />
            </span>
            <div className="min-w-0">
              <h1 className="break-words text-xl font-semibold tracking-tight text-slate-900">
                {document.originalFilename}
              </h1>
              <p className="mt-0.5 text-sm text-slate-500">{formatBytes(document.sizeBytes)}</p>
            </div>
          </div>
          <DocumentStatusBadge
            status={document.status}
            reindexRequired={document.reindexRequired}
          />
        </div>

        {document.status === 'FAILED' && (
          <Alert variant="error" title="Processing failed">
            {document.failureReason ?? 'Document processing failed. You can try reprocessing it.'}
          </Alert>
        )}

        {document.reindexRequired && (
          <Alert variant="warning" title="Reindexing required">
            This document was indexed with a previous embedding profile. Reprocess it before using
            it in chat so vector search matches the active profile.
          </Alert>
        )}

        <dl className="grid gap-4 sm:grid-cols-2 lg:grid-cols-3">
          <div>
            <dt className="text-xs font-medium tracking-wide text-slate-500 uppercase">
              Page count
            </dt>
            <dd className="mt-1 text-sm font-medium text-slate-900">
              {document.pageCount ?? '—'}
            </dd>
          </div>
          <div>
            <dt className="text-xs font-medium tracking-wide text-slate-500 uppercase">
              Chunk count
            </dt>
            <dd className="mt-1 text-sm font-medium text-slate-900">
              {document.chunkCount ?? '—'}
            </dd>
          </div>
          <div>
            <dt className="text-xs font-medium tracking-wide text-slate-500 uppercase">
              Processing attempts
            </dt>
            <dd className="mt-1 text-sm font-medium text-slate-900">
              {document.processingAttempts}
            </dd>
          </div>
          <div className="sm:col-span-2 lg:col-span-3">
            <dt className="text-xs font-medium tracking-wide text-slate-500 uppercase">
              Embedding model
            </dt>
            <dd className="mt-1 break-words font-mono text-xs text-slate-800">
              {document.embeddingModel ?? '—'}
            </dd>
          </div>
          <div>
            <dt className="text-xs font-medium tracking-wide text-slate-500 uppercase">
              Processing started
            </dt>
            <dd className="mt-1 text-sm text-slate-900">
              {formatDateTime(document.processingStartedAt)}
            </dd>
          </div>
          <div>
            <dt className="text-xs font-medium tracking-wide text-slate-500 uppercase">
              Processing completed
            </dt>
            <dd className="mt-1 text-sm text-slate-900">
              {formatDateTime(document.processingCompletedAt)}
            </dd>
          </div>
          <div>
            <dt className="text-xs font-medium tracking-wide text-slate-500 uppercase">Uploaded</dt>
            <dd className="mt-1 text-sm text-slate-900">{formatDateTime(document.createdAt)}</dd>
          </div>
          <div>
            <dt className="text-xs font-medium tracking-wide text-slate-500 uppercase">
              Last updated
            </dt>
            <dd className="mt-1 text-sm text-slate-900">{formatDateTime(document.updatedAt)}</dd>
          </div>
        </dl>
      </CardContent>
    </Card>
  );
}
