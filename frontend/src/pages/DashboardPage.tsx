import {
  CheckCircle2,
  Clock,
  FileText,
  MessageSquare,
  Plus,
  Upload,
  XCircle,
} from 'lucide-react';
import { useEffect, useState } from 'react';
import { Link } from 'react-router';
import * as dashboardApi from '../api/dashboardApi';
import { getUserFriendlyErrorMessage, parseApiError } from '../api/errors';
import {
  Alert,
  Badge,
  Button,
  Card,
  CardContent,
  CardHeader,
  EmptyState,
} from '../components/ui';
import type { DashboardSummary } from '../types';
import { formatRelativeTime } from '../utils/format';

interface StatCardProps {
  readonly label: string;
  readonly value: number;
  readonly to: string;
  readonly icon: typeof FileText;
  readonly toneClass: string;
}

function StatCard({ label, value, to, icon: Icon, toneClass }: StatCardProps) {
  return (
    <Link
      to={to}
      className="group block rounded-xl border border-slate-200 bg-white p-5 shadow-sm transition-colors hover:border-indigo-300 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600"
    >
      <div className="flex items-center justify-between gap-3">
        <p className="text-sm font-medium text-slate-600">{label}</p>
        <span className={`flex size-9 shrink-0 items-center justify-center rounded-lg ${toneClass}`}>
          <Icon aria-hidden="true" className="size-4" />
        </span>
      </div>
      <p className="mt-3 text-3xl font-semibold tracking-tight text-slate-900">{value}</p>
    </Link>
  );
}

function DashboardSkeleton() {
  return (
    <div role="status" aria-label="Loading dashboard" className="space-y-6">
      <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-5">
        {Array.from({ length: 5 }).map((_, index) => (
          <div
            key={index}
            className="h-28 animate-pulse rounded-xl border border-slate-200 bg-white p-5"
          />
        ))}
      </div>
      <div className="h-56 animate-pulse rounded-xl border border-slate-200 bg-white" />
      <span className="sr-only">Loading dashboard summary…</span>
    </div>
  );
}

export function DashboardPage() {
  const [summary, setSummary] = useState<DashboardSummary | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<{ message: string; traceId?: string } | null>(null);
  const [reloadCount, setReloadCount] = useState(0);

  useEffect(() => {
    let active = true;
    const controller = new AbortController();

    void dashboardApi
      .getSummary(controller.signal)
      .then((data) => {
        if (!active) {
          return;
        }
        setSummary(data);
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
  }, [reloadCount]);

  function handleRetry() {
    setLoading(true);
    setError(null);
    setReloadCount((count) => count + 1);
  }

  return (
    <div className="mx-auto max-w-6xl space-y-6 px-4 py-8 sm:px-6 lg:px-8">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="text-2xl font-semibold tracking-tight text-slate-900">Dashboard</h1>
          <p className="mt-1 text-sm text-slate-600">
            Track your uploaded PDFs and jump back into recent conversations.
          </p>
        </div>
        <div className="flex flex-wrap items-center gap-2">
          <Link
            to="/documents/upload"
            className="inline-flex items-center justify-center gap-2 rounded-lg bg-indigo-600 px-4 py-2 text-sm font-medium text-white shadow-sm transition-colors hover:bg-indigo-700 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600"
          >
            <Upload aria-hidden="true" className="size-4" />
            Upload PDF
          </Link>
          <Link
            to="/chat"
            className="inline-flex items-center justify-center gap-2 rounded-lg border border-slate-300 bg-white px-4 py-2 text-sm font-medium text-slate-700 shadow-sm transition-colors hover:bg-slate-50 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600"
          >
            <Plus aria-hidden="true" className="size-4" />
            Start new chat
          </Link>
        </div>
      </div>

      {loading ? (
        <DashboardSkeleton />
      ) : error ? (
        <Alert
          variant="error"
          title="Could not load dashboard"
          traceId={error.traceId}
          action={
            <Button variant="secondary" size="sm" onClick={handleRetry}>
              Retry
            </Button>
          }
        >
          {error.message}
        </Alert>
      ) : (
        summary && (
          <>
            <section
              aria-label="Workspace statistics"
              className="grid gap-4 sm:grid-cols-2 lg:grid-cols-5"
            >
              <StatCard
                label="Total documents"
                value={summary.totalDocuments}
                to="/documents"
                icon={FileText}
                toneClass="bg-indigo-50 text-indigo-600"
              />
              <StatCard
                label="Completed"
                value={summary.completedDocuments}
                to="/documents?status=COMPLETED"
                icon={CheckCircle2}
                toneClass="bg-emerald-50 text-emerald-600"
              />
              <StatCard
                label="Processing"
                value={summary.processingDocuments}
                to="/documents?status=PROCESSING"
                icon={Clock}
                toneClass="bg-sky-50 text-sky-600"
              />
              <StatCard
                label="Failed"
                value={summary.failedDocuments}
                to="/documents?status=FAILED"
                icon={XCircle}
                toneClass="bg-rose-50 text-rose-600"
              />
              <StatCard
                label="Total conversations"
                value={summary.totalConversations}
                to="/conversations"
                icon={MessageSquare}
                toneClass="bg-amber-50 text-amber-700"
              />
            </section>

            {summary.totalDocuments === 0 ? (
              <EmptyState
                icon={<Upload aria-hidden="true" className="size-6" />}
                title="Upload your first PDF"
                description="Add a PDF document to extract, index, and ask cited questions across its pages."
                action={
                  <Link
                    to="/documents/upload"
                    className="inline-flex items-center justify-center gap-2 rounded-lg bg-indigo-600 px-4 py-2 text-sm font-medium text-white shadow-sm transition-colors hover:bg-indigo-700 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600"
                  >
                    <Upload aria-hidden="true" className="size-4" />
                    Upload PDF
                  </Link>
                }
              />
            ) : (
              <Card>
                <CardHeader
                  title="Recent conversations"
                  description="Your five most recently updated conversations."
                  action={
                    <Link
                      to="/conversations"
                      className="rounded text-sm font-medium text-indigo-600 hover:text-indigo-700 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600"
                    >
                      View all
                    </Link>
                  }
                />
                <CardContent className="p-0">
                  {summary.recentConversations.length === 0 ? (
                    <div className="px-5 py-8 text-center">
                      <p className="text-sm text-slate-600">
                        No conversations yet. Start a chat to ask questions about your PDFs.
                      </p>
                      <Link
                        to="/chat"
                        className="mt-3 inline-flex items-center gap-1.5 rounded text-sm font-medium text-indigo-600 hover:text-indigo-700 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600"
                      >
                        Start new chat
                      </Link>
                    </div>
                  ) : (
                    <ul className="divide-y divide-slate-100">
                      {summary.recentConversations.slice(0, 5).map((conversation) => (
                        <li key={conversation.id}>
                          <Link
                            to={`/chat/${encodeURIComponent(conversation.id)}`}
                            className="flex flex-wrap items-center justify-between gap-3 px-5 py-3.5 transition-colors hover:bg-slate-50 focus-visible:outline-2 focus-visible:outline-offset-[-2px] focus-visible:outline-indigo-600"
                          >
                            <div className="min-w-0 flex-1">
                              <p className="truncate text-sm font-medium text-slate-900">
                                {conversation.title}
                              </p>
                              <div className="mt-1 flex flex-wrap items-center gap-2">
                                <Badge variant={conversation.documentName ? 'info' : 'neutral'}>
                                  {conversation.documentName ?? 'All documents'}
                                </Badge>
                              </div>
                            </div>
                            <span className="shrink-0 text-xs text-slate-500">
                              {formatRelativeTime(conversation.updatedAt)}
                            </span>
                          </Link>
                        </li>
                      ))}
                    </ul>
                  )}
                </CardContent>
              </Card>
            )}
          </>
        )
      )}
    </div>
  );
}
