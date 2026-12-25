import {
  Eye,
  FileText,
  MessageSquare,
  RefreshCw,
  Trash2,
  Upload,
} from 'lucide-react';
import { useCallback, useEffect, useState } from 'react';
import { Link, useSearchParams } from 'react-router';
import * as documentApi from '../api/documentApi';
import { getUserFriendlyErrorMessage, parseApiError } from '../api/errors';
import { DocumentStatusBadge } from '../components/documents/DocumentStatusBadge';
import {
  Alert,
  Button,
  Card,
  ConfirmDialog,
  EmptyState,
  Pagination,
  Spinner,
} from '../components/ui';
import { usePolling } from '../hooks/usePolling';
import { useToast } from '../hooks/useToast';
import type {
  DocumentSort,
  DocumentStatus,
  DocumentSummary,
  PageResponse,
} from '../types';
import { formatBytes, formatDateTime, truncateText } from '../utils/format';

const PAGE_SIZE = 20;
const STATUS_VALUES: readonly DocumentStatus[] = ['UPLOADED', 'PROCESSING', 'COMPLETED', 'FAILED'];
const SORT_OPTIONS: readonly { readonly value: DocumentSort; readonly label: string }[] = [
  { value: 'createdAt,desc', label: 'Newest first' },
  { value: 'createdAt,asc', label: 'Oldest first' },
  { value: 'updatedAt,desc', label: 'Recently updated' },
  { value: 'originalFilename,asc', label: 'Name (A–Z)' },
  { value: 'sizeBytes,desc', label: 'Largest size' },
  { value: 'status,asc', label: 'Status' },
];

function parseStatusParam(raw: string | null): DocumentStatus | undefined {
  if (!raw) {
    return undefined;
  }
  return STATUS_VALUES.includes(raw as DocumentStatus) ? (raw as DocumentStatus) : undefined;
}

function isActiveStatus(status: DocumentStatus): boolean {
  return status === 'UPLOADED' || status === 'PROCESSING';
}

function canReprocess(doc: DocumentSummary): boolean {
  return doc.status === 'FAILED' || (doc.status === 'COMPLETED' && doc.reindexRequired);
}

function canChat(doc: DocumentSummary): boolean {
  return doc.status === 'COMPLETED' && !doc.reindexRequired;
}

export function DocumentsPage() {
  const [searchParams, setSearchParams] = useSearchParams();
  const { showToast } = useToast();

  const statusFilter = parseStatusParam(searchParams.get('status'));
  const [page, setPage] = useState(0);
  const [sort, setSort] = useState<DocumentSort>('createdAt,desc');
  const [pageData, setPageData] = useState<PageResponse<DocumentSummary> | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<{ message: string; traceId?: string } | null>(null);
  const [actionError, setActionError] = useState<{ message: string; traceId?: string } | null>(
    null,
  );
  const [reprocessingId, setReprocessingId] = useState<string | null>(null);
  const [deleteTarget, setDeleteTarget] = useState<DocumentSummary | null>(null);
  const [deleting, setDeleting] = useState(false);
  const [reloadCount, setReloadCount] = useState(0);

  const fetchList = useCallback(
    async (signal?: AbortSignal) => {
      return documentApi.list(
        { page, size: PAGE_SIZE, status: statusFilter, sort },
        signal,
      );
    },
    [page, statusFilter, sort],
  );

  useEffect(() => {
    let active = true;
    const controller = new AbortController();

    void fetchList(controller.signal)
      .then((data) => {
        if (!active) {
          return;
        }
        setPageData(data);
        setError(null);
        setLoading(false);
      })
      .catch((rawError: unknown) => {
        if (!active) {
          return;
        }
        const apiError = parseApiError(rawError);
        if (apiError.isCanceled) {
          return;
        }
        setError({
          message: getUserFriendlyErrorMessage(apiError),
          traceId: apiError.traceId,
        });
        setLoading(false);
      });

    return () => {
      active = false;
      controller.abort();
    };
  }, [fetchList, reloadCount]);

  const hasActiveDocuments = Boolean(
    pageData?.content.some((doc) => isActiveStatus(doc.status)),
  );

  // Poll the current paginated list endpoint ONCE per interval rather than N separate status calls.
  const polling = usePolling({
    enabled: !loading && !error && hasActiveDocuments,
    resetKey: `${page}:${statusFilter ?? 'ALL'}:${sort}`,
    poll: useCallback(
      async (signal: AbortSignal) => {
        const updated = await fetchList(signal);
        setPageData(updated);
      },
      [fetchList],
    ),
  });

  function triggerReload() {
    setLoading(true);
    setError(null);
    setReloadCount((count) => count + 1);
  }

  function handleStatusFilterChange(next: string) {
    setPage(0);
    setLoading(true);
    setError(null);
    setActionError(null);
    const nextParams = new URLSearchParams(searchParams);
    if (next === 'ALL') {
      nextParams.delete('status');
    } else {
      nextParams.set('status', next);
    }
    setSearchParams(nextParams, { replace: true });
  }

  function handleSortChange(nextSort: DocumentSort) {
    setPage(0);
    setLoading(true);
    setError(null);
    setSort(nextSort);
  }

  function handlePageChange(nextPage: number) {
    setLoading(true);
    setError(null);
    setPage(nextPage);
  }

  async function handleReprocess(doc: DocumentSummary) {
    if (reprocessingId !== null) {
      return;
    }
    setActionError(null);
    setReprocessingId(doc.id);
    try {
      const updated = await documentApi.reprocess(doc.id);
      setPageData((current) =>
        current
          ? {
              ...current,
              content: current.content.map((item) =>
                item.id === doc.id
                  ? {
                      ...item,
                      status: updated.status,
                      failureReason: updated.failureReason,
                      updatedAt: updated.updatedAt,
                    }
                  : item,
              ),
            }
          : current,
      );
      polling.resetBackoff();
      showToast({
        variant: 'success',
        title: 'Reprocessing queued',
        message: `${doc.originalFilename} has been queued for reprocessing.`,
      });
    } catch (rawError: unknown) {
      const apiError = parseApiError(rawError);
      if (apiError.isCanceled) {
        return;
      }
      setActionError({
        message: getUserFriendlyErrorMessage(apiError),
        traceId: apiError.traceId,
      });
    } finally {
      setReprocessingId(null);
    }
  }

  async function handleConfirmDelete() {
    if (!deleteTarget || deleting) {
      return;
    }
    const target = deleteTarget;
    setActionError(null);
    setDeleting(true);
    try {
      await documentApi.remove(target.id);
      setDeleteTarget(null);
      showToast({
        variant: 'success',
        title: 'Document deleted',
        message: `${target.originalFilename} was removed.`,
      });
      if (pageData && pageData.content.length === 1 && page > 0) {
        setLoading(true);
        setPage(page - 1);
      } else {
        triggerReload();
      }
    } catch (rawError: unknown) {
      const apiError = parseApiError(rawError);
      setDeleteTarget(null);
      if (apiError.isCanceled) {
        return;
      }
      if (apiError.errorCode === 'DOCUMENT_BUSY') {
        setActionError({
          message: 'This document is currently being processed. Please wait until it finishes.',
          traceId: apiError.traceId,
        });
        triggerReload();
        return;
      }
      setActionError({
        message: getUserFriendlyErrorMessage(apiError),
        traceId: apiError.traceId,
      });
    } finally {
      setDeleting(false);
    }
  }

  function renderActions(doc: DocumentSummary) {
    return (
      <div className="flex flex-wrap items-center gap-1.5">
        <Link
          to={`/documents/${encodeURIComponent(doc.id)}`}
          className="inline-flex items-center gap-1 rounded-lg border border-slate-300 bg-white px-2.5 py-1.5 text-xs font-medium text-slate-700 hover:bg-slate-50 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600"
        >
          <Eye aria-hidden="true" className="size-3.5" />
          Details
        </Link>
        {canChat(doc) && (
          <Link
            to={`/chat?documentId=${encodeURIComponent(doc.id)}`}
            className="inline-flex items-center gap-1 rounded-lg bg-indigo-50 px-2.5 py-1.5 text-xs font-medium text-indigo-700 hover:bg-indigo-100 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600"
          >
            <MessageSquare aria-hidden="true" className="size-3.5" />
            Chat
          </Link>
        )}
        {canReprocess(doc) && (
          <Button
            variant="secondary"
            size="sm"
            loading={reprocessingId === doc.id}
            disabled={reprocessingId !== null && reprocessingId !== doc.id}
            onClick={() => void handleReprocess(doc)}
          >
            <RefreshCw aria-hidden="true" className="size-3.5" />
            Reprocess
          </Button>
        )}
        <Button
          variant="ghost"
          size="sm"
          disabled={doc.status === 'PROCESSING' || deleting}
          onClick={() => setDeleteTarget(doc)}
          aria-label={`Delete ${doc.originalFilename}`}
          className="text-rose-700 hover:bg-rose-50 hover:text-rose-800"
        >
          <Trash2 aria-hidden="true" className="size-3.5" />
          Delete
        </Button>
      </div>
    );
  }

  return (
    <div className="mx-auto max-w-6xl space-y-6 px-4 py-8 sm:px-6 lg:px-8">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="text-2xl font-semibold tracking-tight text-slate-900">Documents</h1>
          <p className="mt-1 text-sm text-slate-600">
            Manage uploaded PDFs, monitor processing status, and reindex documents when needed.
          </p>
        </div>
        <Link
          to="/documents/upload"
          className="inline-flex items-center justify-center gap-2 rounded-lg bg-indigo-600 px-4 py-2 text-sm font-medium text-white shadow-sm transition-colors hover:bg-indigo-700 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600"
        >
          <Upload aria-hidden="true" className="size-4" />
          Upload PDF
        </Link>
      </div>

      {/* Filters and sort */}
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="flex flex-wrap items-center gap-3">
          <div>
            <label htmlFor="documents-status-filter" className="sr-only">
              Filter by status
            </label>
            <select
              id="documents-status-filter"
              value={statusFilter ?? 'ALL'}
              onChange={(e) => handleStatusFilterChange(e.target.value)}
              className="rounded-lg border border-slate-300 bg-white px-3 py-2 text-sm text-slate-700 shadow-sm focus:border-indigo-600 focus:outline-2 focus:outline-offset-0 focus:outline-indigo-600"
            >
              <option value="ALL">All statuses</option>
              <option value="UPLOADED">Uploaded</option>
              <option value="PROCESSING">Processing</option>
              <option value="COMPLETED">Completed</option>
              <option value="FAILED">Failed</option>
            </select>
          </div>
          <div>
            <label htmlFor="documents-sort" className="sr-only">
              Sort documents
            </label>
            <select
              id="documents-sort"
              value={sort}
              onChange={(e) => handleSortChange(e.target.value as DocumentSort)}
              className="rounded-lg border border-slate-300 bg-white px-3 py-2 text-sm text-slate-700 shadow-sm focus:border-indigo-600 focus:outline-2 focus:outline-offset-0 focus:outline-indigo-600"
            >
              {SORT_OPTIONS.map((option) => (
                <option key={option.value} value={option.value}>
                  {option.label}
                </option>
              ))}
            </select>
          </div>
        </div>

        <Button variant="secondary" size="sm" onClick={triggerReload}>
          <RefreshCw aria-hidden="true" className="size-3.5" />
          Refresh
        </Button>
      </div>

      {polling.hasFailureWarning && (
        <Alert
          variant="warning"
          title="Live status updates delayed"
          action={
            <Button variant="secondary" size="sm" onClick={polling.resetBackoff}>
              Retry updates
            </Button>
          }
        >
          Unable to refresh document status automatically. Showing the last loaded list.
        </Alert>
      )}

      {actionError && (
        <Alert
          variant="error"
          traceId={actionError.traceId}
          onDismiss={() => setActionError(null)}
        >
          {actionError.message}
        </Alert>
      )}

      {loading ? (
        <div className="flex items-center justify-center rounded-xl border border-slate-200 bg-white py-16">
          <Spinner size="lg" label="Loading documents…" />
        </div>
      ) : error ? (
        <Alert
          variant="error"
          title="Could not load documents"
          traceId={error.traceId}
          action={
            <Button variant="secondary" size="sm" onClick={triggerReload}>
              Retry
            </Button>
          }
        >
          {error.message}
        </Alert>
      ) : !pageData || pageData.content.length === 0 ? (
        <EmptyState
          icon={<FileText aria-hidden="true" className="size-6" />}
          title={statusFilter ? 'No matching documents' : 'No documents uploaded yet'}
          description={
            statusFilter
              ? 'No documents match the selected status filter.'
              : 'Upload your first PDF to start indexing and asking cited questions.'
          }
          action={
            statusFilter ? (
              <Button variant="secondary" onClick={() => handleStatusFilterChange('ALL')}>
                Clear filter
              </Button>
            ) : (
              <Link
                to="/documents/upload"
                className="inline-flex items-center justify-center gap-2 rounded-lg bg-indigo-600 px-4 py-2 text-sm font-medium text-white shadow-sm transition-colors hover:bg-indigo-700 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600"
              >
                <Upload aria-hidden="true" className="size-4" />
                Upload PDF
              </Link>
            )
          }
        />
      ) : (
        <div className="space-y-4">
          {/* Desktop table */}
          <Card className="hidden overflow-hidden md:block">
            <div className="overflow-x-auto">
              <table className="min-w-full divide-y divide-slate-200 text-left text-sm">
                <thead className="bg-slate-50 text-xs font-medium tracking-wide text-slate-500 uppercase">
                  <tr>
                    <th scope="col" className="px-4 py-3">
                      Document
                    </th>
                    <th scope="col" className="px-4 py-3">
                      Status
                    </th>
                    <th scope="col" className="px-4 py-3">
                      Size
                    </th>
                    <th scope="col" className="px-4 py-3">
                      Pages / Chunks
                    </th>
                    <th scope="col" className="px-4 py-3">
                      Updated
                    </th>
                    <th scope="col" className="px-4 py-3">
                      Actions
                    </th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-slate-100 bg-white">
                  {pageData.content.map((doc) => (
                    <tr key={doc.id} className="align-top hover:bg-slate-50/60">
                      <td className="max-w-xs px-4 py-3.5">
                        <Link
                          to={`/documents/${encodeURIComponent(doc.id)}`}
                          className="block truncate rounded font-medium text-slate-900 hover:text-indigo-700 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600"
                        >
                          {doc.originalFilename}
                        </Link>
                        {doc.status === 'FAILED' && doc.failureReason && (
                          <p className="mt-1 text-xs text-rose-700">
                            {truncateText(doc.failureReason, 100)}
                          </p>
                        )}
                      </td>
                      <td className="px-4 py-3.5">
                        <DocumentStatusBadge
                          status={doc.status}
                          reindexRequired={doc.reindexRequired}
                        />
                      </td>
                      <td className="whitespace-nowrap px-4 py-3.5 text-slate-600">
                        {formatBytes(doc.sizeBytes)}
                      </td>
                      <td className="whitespace-nowrap px-4 py-3.5 text-slate-600">
                        {doc.pageCount ?? '—'} / {doc.chunkCount ?? '—'}
                      </td>
                      <td className="whitespace-nowrap px-4 py-3.5 text-xs text-slate-500">
                        {formatDateTime(doc.updatedAt)}
                      </td>
                      <td className="px-4 py-3.5">{renderActions(doc)}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </Card>

          {/* Mobile cards */}
          <div className="space-y-3 md:hidden">
            {pageData.content.map((doc) => (
              <Card key={doc.id} className="p-4">
                <div className="flex flex-wrap items-start justify-between gap-2">
                  <Link
                    to={`/documents/${encodeURIComponent(doc.id)}`}
                    className="min-w-0 break-words rounded text-sm font-medium text-slate-900 hover:text-indigo-700 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600"
                  >
                    {doc.originalFilename}
                  </Link>
                  <DocumentStatusBadge
                    status={doc.status}
                    reindexRequired={doc.reindexRequired}
                  />
                </div>
                <dl className="mt-3 grid grid-cols-2 gap-2 text-xs text-slate-600">
                  <div>
                    <dt className="text-slate-400">Size</dt>
                    <dd>{formatBytes(doc.sizeBytes)}</dd>
                  </div>
                  <div>
                    <dt className="text-slate-400">Pages / Chunks</dt>
                    <dd>
                      {doc.pageCount ?? '—'} / {doc.chunkCount ?? '—'}
                    </dd>
                  </div>
                  <div className="col-span-2">
                    <dt className="text-slate-400">Updated</dt>
                    <dd>{formatDateTime(doc.updatedAt)}</dd>
                  </div>
                </dl>
                {doc.status === 'FAILED' && doc.failureReason && (
                  <p className="mt-2 text-xs text-rose-700">{doc.failureReason}</p>
                )}
                <div className="mt-3 border-t border-slate-100 pt-3">{renderActions(doc)}</div>
              </Card>
            ))}
          </div>

          <Pagination
            page={pageData.page}
            totalPages={pageData.totalPages}
            totalElements={pageData.totalElements}
            onPageChange={handlePageChange}
          />
        </div>
      )}

      <ConfirmDialog
        open={deleteTarget !== null}
        title="Delete document"
        description={
          deleteTarget
            ? `Delete "${deleteTarget.originalFilename}"? This permanently removes the PDF, its indexed chunks, and any conversations scoped to this document.`
            : ''
        }
        confirmLabel="Delete document"
        variant="danger"
        loading={deleting}
        onConfirm={() => void handleConfirmDelete()}
        onCancel={() => setDeleteTarget(null)}
      />
    </div>
  );
}
