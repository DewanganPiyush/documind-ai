import { MessageSquare, Plus, Trash2 } from 'lucide-react';
import { useEffect, useState } from 'react';
import { Link } from 'react-router';
import * as conversationApi from '../api/conversationApi';
import { getUserFriendlyErrorMessage, parseApiError } from '../api/errors';
import {
  Alert,
  Badge,
  Button,
  Card,
  ConfirmDialog,
  EmptyState,
  Pagination,
  Spinner,
} from '../components/ui';
import { useToast } from '../hooks/useToast';
import type { Conversation, PageResponse } from '../types';
import { formatDateTime, formatRelativeTime } from '../utils/format';

const PAGE_SIZE = 20;

export function ConversationsPage() {
  const { showToast } = useToast();

  const [page, setPage] = useState(0);
  const [pageData, setPageData] = useState<PageResponse<Conversation> | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<{ message: string; traceId?: string } | null>(null);
  const [deleteTarget, setDeleteTarget] = useState<Conversation | null>(null);
  const [deleting, setDeleting] = useState(false);
  const [reloadCount, setReloadCount] = useState(0);

  useEffect(() => {
    let active = true;
    const controller = new AbortController();

    void conversationApi
      .list(page, PAGE_SIZE, controller.signal)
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
  }, [page, reloadCount]);

  function handleRetry() {
    setLoading(true);
    setError(null);
    setReloadCount((count) => count + 1);
  }

  function handlePageChange(nextPage: number) {
    setLoading(true);
    setError(null);
    setPage(nextPage);
  }

  async function handleConfirmDelete() {
    if (!deleteTarget || deleting) {
      return;
    }
    const target = deleteTarget;
    setDeleting(true);
    try {
      await conversationApi.remove(target.id);
      setDeleteTarget(null);
      showToast({
        variant: 'success',
        title: 'Conversation deleted',
        message: `"${target.title}" was deleted.`,
      });
      if (pageData && pageData.content.length === 1 && page > 0) {
        setLoading(true);
        setPage(page - 1);
      } else {
        handleRetry();
      }
    } catch (rawError: unknown) {
      const apiError = parseApiError(rawError);
      setDeleteTarget(null);
      if (!apiError.isCanceled) {
        showToast({
          variant: 'error',
          title: 'Could not delete conversation',
          message: getUserFriendlyErrorMessage(apiError),
        });
      }
    } finally {
      setDeleting(false);
    }
  }

  return (
    <div className="mx-auto max-w-5xl space-y-6 px-4 py-8 sm:px-6 lg:px-8">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="text-2xl font-semibold tracking-tight text-slate-900">Conversations</h1>
          <p className="mt-1 text-sm text-slate-600">
            Browse your previous Q&amp;A threads and continue any conversation.
          </p>
        </div>
        <Link
          to="/chat?new=1"
          className="inline-flex items-center justify-center gap-2 rounded-lg bg-indigo-600 px-4 py-2 text-sm font-medium text-white shadow-sm transition-colors hover:bg-indigo-700 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600"
        >
          <Plus aria-hidden="true" className="size-4" />
          New conversation
        </Link>
      </div>

      {loading ? (
        <div className="flex items-center justify-center rounded-xl border border-slate-200 bg-white py-16">
          <Spinner size="lg" label="Loading conversations…" />
        </div>
      ) : error ? (
        <Alert
          variant="error"
          title="Could not load conversations"
          traceId={error.traceId}
          action={
            <Button variant="secondary" size="sm" onClick={handleRetry}>
              Retry
            </Button>
          }
        >
          {error.message}
        </Alert>
      ) : !pageData || pageData.content.length === 0 ? (
        <EmptyState
          icon={<MessageSquare aria-hidden="true" className="size-6" />}
          title="No conversations yet"
          description="Start a new chat to ask questions across all of your PDFs or focus on one document."
          action={
            <Link
              to="/chat?new=1"
              className="inline-flex items-center justify-center gap-2 rounded-lg bg-indigo-600 px-4 py-2 text-sm font-medium text-white shadow-sm hover:bg-indigo-700 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600"
            >
              <Plus aria-hidden="true" className="size-4" />
              New conversation
            </Link>
          }
        />
      ) : (
        <div className="space-y-4">
          <Card className="overflow-hidden">
            <ul className="divide-y divide-slate-100">
              {pageData.content.map((conversation) => (
                <li
                  key={conversation.id}
                  className="flex flex-wrap items-center justify-between gap-3 px-5 py-4 hover:bg-slate-50/70"
                >
                  <div className="min-w-0 flex-1">
                    <Link
                      to={`/chat/${encodeURIComponent(conversation.id)}`}
                      className="block truncate rounded text-sm font-medium text-slate-900 hover:text-indigo-700 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600"
                    >
                      {conversation.title}
                    </Link>
                    <div className="mt-1 flex flex-wrap items-center gap-2 text-xs text-slate-500">
                      <Badge variant={conversation.documentName ? 'info' : 'neutral'}>
                        {conversation.documentName ?? 'All documents'}
                      </Badge>
                      <span title={formatDateTime(conversation.updatedAt)}>
                        Updated {formatRelativeTime(conversation.updatedAt)}
                      </span>
                    </div>
                  </div>
                  <div className="flex shrink-0 items-center gap-2">
                    <Link
                      to={`/chat/${encodeURIComponent(conversation.id)}`}
                      className="inline-flex items-center rounded-lg border border-slate-300 bg-white px-3 py-1.5 text-xs font-medium text-slate-700 hover:bg-slate-50 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600"
                    >
                      Open
                    </Link>
                    <Button
                      variant="ghost"
                      size="sm"
                      disabled={deleting}
                      aria-label={`Delete conversation ${conversation.title}`}
                      onClick={() => setDeleteTarget(conversation)}
                      className="text-rose-700 hover:bg-rose-50 hover:text-rose-800"
                    >
                      <Trash2 aria-hidden="true" className="size-3.5" />
                      Delete
                    </Button>
                  </div>
                </li>
              ))}
            </ul>
          </Card>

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
        title="Delete conversation"
        description={
          deleteTarget
            ? `Delete "${deleteTarget.title}"? All messages in this conversation will be permanently removed.`
            : ''
        }
        confirmLabel="Delete conversation"
        variant="danger"
        loading={deleting}
        onConfirm={() => void handleConfirmDelete()}
        onCancel={() => setDeleteTarget(null)}
      />
    </div>
  );
}
