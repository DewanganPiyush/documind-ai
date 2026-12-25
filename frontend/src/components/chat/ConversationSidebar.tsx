import { MessageSquare, Plus, Trash2 } from 'lucide-react';
import type { Conversation } from '../../types';
import { formatRelativeTime } from '../../utils/format';
import { Alert, Badge, Button, Spinner } from '../ui';

export interface ConversationSidebarProps {
  readonly conversations: readonly Conversation[];
  readonly activeConversationId?: string;
  readonly loading: boolean;
  readonly loadingMore: boolean;
  readonly hasMore: boolean;
  readonly error: string | null;
  readonly onRetry: () => void;
  readonly onLoadMore: () => void;
  readonly onNewConversation: () => void;
  readonly onSelectConversation: (conversationId: string) => void;
  readonly onRequestDelete: (conversation: Conversation) => void;
}

export function ConversationSidebar({
  conversations,
  activeConversationId,
  loading,
  loadingMore,
  hasMore,
  error,
  onRetry,
  onLoadMore,
  onNewConversation,
  onSelectConversation,
  onRequestDelete,
}: ConversationSidebarProps) {
  return (
    <div className="flex h-full flex-col bg-white">
      <div className="border-b border-slate-200 p-3">
        <Button onClick={onNewConversation} className="w-full">
          <Plus aria-hidden="true" className="size-4" />
          New conversation
        </Button>
      </div>

      <div className="flex-1 overflow-y-auto p-2">
        {loading ? (
          <div className="flex items-center justify-center py-10">
            <Spinner label="Loading conversations…" />
          </div>
        ) : error ? (
          <div className="p-2">
            <Alert
              variant="error"
              action={
                <Button variant="secondary" size="sm" onClick={onRetry}>
                  Retry
                </Button>
              }
            >
              {error}
            </Alert>
          </div>
        ) : conversations.length === 0 ? (
          <div className="px-3 py-8 text-center">
            <MessageSquare aria-hidden="true" className="mx-auto size-6 text-slate-400" />
            <p className="mt-2 text-xs text-slate-500">
              No conversations yet. Start one to ask questions about your documents.
            </p>
          </div>
        ) : (
          <ul className="space-y-1">
            {conversations.map((conversation) => {
              const isActive = conversation.id === activeConversationId;
              return (
                <li
                  key={conversation.id}
                  className={`group flex items-start gap-1 rounded-lg p-1 transition-colors ${
                    isActive ? 'bg-indigo-50' : 'hover:bg-slate-50'
                  }`}
                >
                  <button
                    type="button"
                    onClick={() => onSelectConversation(conversation.id)}
                    aria-current={isActive ? 'page' : undefined}
                    className="min-w-0 flex-1 rounded-md px-2 py-1.5 text-left focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600"
                  >
                    <p
                      className={`truncate text-sm font-medium ${
                        isActive ? 'text-indigo-900' : 'text-slate-900'
                      }`}
                    >
                      {conversation.title}
                    </p>
                    <div className="mt-1 flex flex-wrap items-center gap-1.5">
                      <Badge
                        variant={conversation.documentName ? 'info' : 'neutral'}
                        className="max-w-full truncate"
                      >
                        <span className="truncate">
                          {conversation.documentName ?? 'All documents'}
                        </span>
                      </Badge>
                      <span className="text-[11px] text-slate-500">
                        {formatRelativeTime(conversation.updatedAt)}
                      </span>
                    </div>
                  </button>
                  <button
                    type="button"
                    onClick={() => onRequestDelete(conversation)}
                    aria-label={`Delete conversation ${conversation.title}`}
                    className="mt-1 rounded p-1.5 text-slate-400 transition-colors hover:bg-rose-50 hover:text-rose-700 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-rose-600"
                  >
                    <Trash2 aria-hidden="true" className="size-3.5" />
                  </button>
                </li>
              );
            })}
          </ul>
        )}

        {hasMore && !loading && !error && (
          <div className="mt-2 px-1 pb-2">
            <Button
              variant="secondary"
              size="sm"
              loading={loadingMore}
              onClick={onLoadMore}
              className="w-full"
            >
              Load more
            </Button>
          </div>
        )}
      </div>
    </div>
  );
}
