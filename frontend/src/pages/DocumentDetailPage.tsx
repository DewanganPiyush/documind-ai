import { ArrowLeft, FileQuestion, MessageSquare, RefreshCw, Trash2 } from 'lucide-react';
import { useCallback, useEffect, useState } from 'react';
import { Link, useNavigate, useParams } from 'react-router';
import * as documentApi from '../api/documentApi';
import { getUserFriendlyErrorMessage, parseApiError } from '../api/errors';
import { DocumentDetailPanel } from '../components/documents/DocumentDetailPanel';
import { Alert, Button, ConfirmDialog, EmptyState, Spinner } from '../components/ui';
import { usePolling } from '../hooks/usePolling';
import { useToast } from '../hooks/useToast';
import type { DocumentDetail } from '../types';

export function DocumentDetailPage() {
  const { documentId } = useParams<{ documentId: string }>();
  const navigate = useNavigate();
  const { showToast } = useToast();

  const [document, setDocument] = useState<DocumentDetail | null>(null);
  const [loading, setLoading] = useState(true);
  const [notFound, setNotFound] = useState(false);
  const [error, setError] = useState<{ message: string; traceId?: string } | null>(null);
  const [actionError, setActionError] = useState<{ message: string; traceId?: string } | null>(
    null,
  );
  const [reprocessing, setReprocessing] = useState(false);
  const [confirmDeleteOpen, setConfirmDeleteOpen] = useState(false);
  const [deleting, setDeleting] = useState(false);
  const [reloadCount, setReloadCount] = useState(0);

  useEffect(() => {
    if (!documentId) {
      return;
    }
    let active = true;
    const controller = new AbortController();

    void documentApi
      .getDetail(documentId, controller.signal)
      .then((detail) => {
        if (!active) {
          return;
        }
        setDocument(detail);
        setNotFound(false);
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
        if (apiError.status === 404 || apiError.errorCode === 'NOT_FOUND') {
          setNotFound(true);
          setDocument(null);
          setError(null);
        } else {
          setError({
            message: getUserFriendlyErrorMessage(apiError),
            traceId: apiError.traceId,
          });
        }
        setLoading(false);
      });

    return () => {
      active = false;
      controller.abort();
    };
  }, [documentId, reloadCount]);

  const isActive = document?.status === 'UPLOADED' || document?.status === 'PROCESSING';

  // DocumentDetailPage polls the lightweight GET /documents/{id}/status endpoint and refreshes
  // full metadata once the document reaches COMPLETED or FAILED.
  const polling = usePolling({
    enabled: !loading && !notFound && !error && Boolean(document) && isActive,
    resetKey: document?.id,
    poll: useCallback(
      async (signal: AbortSignal) => {
        if (!documentId) {
          return;
        }
        const statusResp = await documentApi.getStatus(documentId, signal);
        if (statusResp.status === 'COMPLETED' || statusResp.status === 'FAILED') {
          const fullDetail = await documentApi.getDetail(documentId, signal);
          setDocument(fullDetail);
          return;
        }
        setDocument((current) =>
          current
            ? {
                ...current,
                status: statusResp.status,
                failureReason: statusResp.failureReason,
                updatedAt: statusResp.updatedAt,
              }
            : current,
        );
      },
      [documentId],
    ),
  });

  function handleRetryLoad() {
    setLoading(true);
    setNotFound(false);
    setError(null);
    setReloadCount((count) => count + 1);
  }

  async function handleReprocess() {
    if (!document || reprocessing) {
      return;
    }
    setActionError(null);
    setReprocessing(true);
    try {
      const updated = await documentApi.reprocess(document.id);
      setDocument((current) =>
        current
          ? {
              ...current,
              status: updated.status,
              failureReason: updated.failureReason,
              updatedAt: updated.updatedAt,
            }
          : current,
      );
      polling.resetBackoff();
      showToast({
        variant: 'success',
        title: 'Reprocessing queued',
        message: `${document.originalFilename} has been queued for reprocessing.`,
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
      setReprocessing(false);
    }
  }

  async function handleConfirmDelete() {
    if (!document || deleting) {
      return;
    }
    setActionError(null);
    setDeleting(true);
    try {
      await documentApi.remove(document.id);
      setConfirmDeleteOpen(false);
      showToast({
        variant: 'success',
        title: 'Document deleted',
        message: `${document.originalFilename} was removed.`,
      });
      navigate('/documents', { replace: true });
    } catch (rawError: unknown) {
      const apiError = parseApiError(rawError);
      setConfirmDeleteOpen(false);
      if (apiError.isCanceled) {
        return;
      }
      if (apiError.errorCode === 'DOCUMENT_BUSY') {
        setActionError({
          message: 'This document is currently being processed. Please wait until it finishes.',
          traceId: apiError.traceId,
        });
        handleRetryLoad();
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

  const eligibleForChat = Boolean(
    document && document.status === 'COMPLETED' && !document.reindexRequired,
  );
  const eligibleForReprocess = Boolean(
    document &&
      (document.status === 'FAILED' ||
        (document.status === 'COMPLETED' && document.reindexRequired)),
  );

  return (
    <div className="mx-auto max-w-4xl space-y-6 px-4 py-8 sm:px-6 lg:px-8">
      <div>
        <Link
          to="/documents"
          className="inline-flex items-center gap-1.5 rounded text-sm font-medium text-slate-600 hover:text-slate-900 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600"
        >
          <ArrowLeft aria-hidden="true" className="size-4" />
          Back to documents
        </Link>
      </div>

      {!documentId || notFound ? (
        <EmptyState
          icon={<FileQuestion aria-hidden="true" className="size-6" />}
          title="Document not found"
          description="This document does not exist or you do not have access to view it."
          action={
            <Link
              to="/documents"
              className="inline-flex items-center justify-center rounded-lg bg-indigo-600 px-4 py-2 text-sm font-medium text-white shadow-sm hover:bg-indigo-700 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600"
            >
              Return to documents
            </Link>
          }
        />
      ) : loading ? (
        <div className="flex items-center justify-center rounded-xl border border-slate-200 bg-white py-16">
          <Spinner size="lg" label="Loading document details…" />
        </div>
      ) : error ? (
        <Alert
          variant="error"
          title="Could not load document"
          traceId={error.traceId}
          action={
            <Button variant="secondary" size="sm" onClick={handleRetryLoad}>
              Retry
            </Button>
          }
        >
          {error.message}
        </Alert>
      ) : (
        document && (
          <>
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
                Unable to check the latest processing status automatically.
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

            <DocumentDetailPanel document={document} />

            <div className="flex flex-wrap items-center gap-2">
              {eligibleForChat && (
                <Link
                  to={`/chat?documentId=${encodeURIComponent(document.id)}`}
                  className="inline-flex items-center justify-center gap-2 rounded-lg bg-indigo-600 px-4 py-2 text-sm font-medium text-white shadow-sm transition-colors hover:bg-indigo-700 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600"
                >
                  <MessageSquare aria-hidden="true" className="size-4" />
                  Chat with this document
                </Link>
              )}
              {eligibleForReprocess && (
                <Button
                  variant="secondary"
                  loading={reprocessing}
                  onClick={() => void handleReprocess()}
                >
                  <RefreshCw aria-hidden="true" className="size-4" />
                  Reprocess document
                </Button>
              )}
              <Button
                variant="danger"
                disabled={document.status === 'PROCESSING' || deleting}
                onClick={() => setConfirmDeleteOpen(true)}
              >
                <Trash2 aria-hidden="true" className="size-4" />
                Delete document
              </Button>
            </div>

            <ConfirmDialog
              open={confirmDeleteOpen}
              title="Delete document"
              description={`Delete "${document.originalFilename}"? This permanently removes the PDF, its indexed chunks, and any conversations scoped to this document.`}
              confirmLabel="Delete document"
              variant="danger"
              loading={deleting}
              onConfirm={() => void handleConfirmDelete()}
              onCancel={() => setConfirmDeleteOpen(false)}
            />
          </>
        )
      )}
    </div>
  );
}
