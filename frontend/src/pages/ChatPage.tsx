import {
  MessageSquare,
  PanelLeft,
  Plus,
  RefreshCw,
  RotateCcw,
  Trash2,
  X,
} from 'lucide-react';
import { useCallback, useEffect, useRef, useState } from 'react';
import { Link, useNavigate, useParams, useSearchParams } from 'react-router';
import * as conversationApi from '../api/conversationApi';
import { getUserFriendlyErrorMessage, parseApiError, toFieldErrorMap } from '../api/errors';
import { ChatComposer } from '../components/chat/ChatComposer';
import { CitationPanel } from '../components/chat/CitationPanel';
import { ConversationSidebar } from '../components/chat/ConversationSidebar';
import { MessageBubble } from '../components/chat/MessageBubble';
import { NewConversationModal } from '../components/chat/NewConversationModal';
import {
  Alert,
  Badge,
  Button,
  ConfirmDialog,
  EmptyState,
  Spinner,
} from '../components/ui';
import { useToast } from '../hooks/useToast';
import type { ChatMessage, CitationSource, Conversation } from '../types';

const CONVERSATIONS_PAGE_SIZE = 20;
const MESSAGES_PAGE_SIZE = 50;
const DEFAULT_CONVERSATION_TITLE = 'New Conversation';

interface ChatErrorState {
  readonly variant: 'error' | 'warning' | 'info';
  readonly message: string;
  readonly traceId?: string;
  readonly linkDocumentId?: string;
  readonly linkLabel?: string;
  readonly canRetry?: boolean;
  readonly requiresHistoryRefresh?: boolean;
}

function findRecoveredPair(
  reloaded: readonly ChatMessage[],
  previousLastId: string | null,
  question: string,
): boolean {
  let startIndex = 0;
  if (previousLastId !== null) {
    const idx = reloaded.findIndex((msg) => msg.id === previousLastId);
    startIndex = idx >= 0 ? idx + 1 : 0;
  }
  for (let i = startIndex; i < reloaded.length - 1; i++) {
    const current = reloaded[i];
    const next = reloaded[i + 1];
    if (
      current.role === 'USER' &&
      current.content.trim() === question &&
      next.role === 'ASSISTANT'
    ) {
      return true;
    }
  }
  return false;
}

async function fetchAllMessagesChronological(
  conversationId: string,
  signal?: AbortSignal,
): Promise<{ messages: ChatMessage[]; page: number; last: boolean }> {
  const firstPage = await conversationApi.getMessages(
    conversationId,
    0,
    MESSAGES_PAGE_SIZE,
    signal,
  );
  const collected = [...firstPage.content];
  let currentPage = firstPage.page;
  let isLast = firstPage.last;

  while (!isLast) {
    const next = await conversationApi.getMessages(
      conversationId,
      currentPage + 1,
      MESSAGES_PAGE_SIZE,
      signal,
    );
    collected.push(...next.content);
    currentPage = next.page;
    isLast = next.last;
  }

  return { messages: collected, page: currentPage, last: isLast };
}

export function ChatPage() {
  const { conversationId } = useParams<{ conversationId: string }>();
  const [searchParams, setSearchParams] = useSearchParams();
  const navigate = useNavigate();
  const { showToast } = useToast();

  // Deep links: /chat?new=1 or /chat?documentId=<id>
  const queryNew = searchParams.get('new') === '1';
  const queryDocumentId = searchParams.get('documentId');
  const [manualModalOpen, setManualModalOpen] = useState(false);
  const modalOpen = manualModalOpen || queryNew || Boolean(queryDocumentId);

  const [mobileDrawerOpen, setMobileDrawerOpen] = useState(false);

  // Sidebar conversation list
  const [conversations, setConversations] = useState<readonly Conversation[]>([]);
  const [sidebarPage, setSidebarPage] = useState(0);
  const [sidebarLast, setSidebarLast] = useState(true);
  const [loadingSidebar, setLoadingSidebar] = useState(true);
  const [loadingMoreSidebar, setLoadingMoreSidebar] = useState(false);
  const [sidebarError, setSidebarError] = useState<string | null>(null);
  const [sidebarReloadCount, setSidebarReloadCount] = useState(0);

  // Active conversation detail & messages
  const [activeConversation, setActiveConversation] = useState<Conversation | null>(null);
  const [messages, setMessages] = useState<readonly ChatMessage[]>([]);
  const [messagesPage, setMessagesPage] = useState(0);
  const [messagesLast, setMessagesLast] = useState(true);
  const [loadingThread, setLoadingThread] = useState(false);
  const [loadingMoreMessages, setLoadingMoreMessages] = useState(false);
  const [threadNotFound, setThreadNotFound] = useState(false);
  const [threadError, setThreadError] = useState<{ message: string; traceId?: string } | null>(
    null,
  );
  const [threadReloadCount, setThreadReloadCount] = useState(0);

  // Composer & sending state
  const [draft, setDraft] = useState('');
  const [pendingQuestion, setPendingQuestion] = useState<string | null>(null);
  const [sending, setSending] = useState(false);
  const [composerError, setComposerError] = useState<string | null>(null);
  const [chatError, setChatError] = useState<ChatErrorState | null>(null);

  // Selected citation for CitationPanel (cleared on conversation change/delete)
  const [selectedCitation, setSelectedCitation] = useState<{
    readonly messageId: string;
    readonly source: CitationSource;
  } | null>(null);

  // Delete confirmation
  const [deleteTarget, setDeleteTarget] = useState<Conversation | null>(null);
  const [deleting, setDeleting] = useState(false);

  const sendingRef = useRef(false);
  const sendAbortRef = useRef<AbortController | null>(null);
  const skipNextThreadFetchIdRef = useRef<string | null>(null);
  const messagesEndRef = useRef<HTMLDivElement>(null);
  const openDrawerButtonRef = useRef<HTMLButtonElement>(null);
  const closeDrawerButtonRef = useRef<HTMLButtonElement>(null);
  const restoreDrawerFocusRef = useRef(true);

  const closeMobileDrawer = useCallback((restoreFocus: boolean) => {
    restoreDrawerFocusRef.current = restoreFocus;
    setMobileDrawerOpen(false);
  }, []);

  // Manage mobile drawer focus and Escape dismissal
  useEffect(() => {
    if (!mobileDrawerOpen) {
      return;
    }
    closeDrawerButtonRef.current?.focus();
    const triggerButton = openDrawerButtonRef.current;

    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        restoreDrawerFocusRef.current = true;
        setMobileDrawerOpen(false);
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => {
      window.removeEventListener('keydown', onKeyDown);
      if (restoreDrawerFocusRef.current && triggerButton?.isConnected) {
        triggerButton.focus();
      }
    };
  }, [mobileDrawerOpen]);

  // Abort in-flight question request on unmount
  useEffect(() => {
    return () => {
      sendAbortRef.current?.abort();
    };
  }, []);

  // Load initial sidebar page
  useEffect(() => {
    let active = true;
    const controller = new AbortController();

    void conversationApi
      .list(0, CONVERSATIONS_PAGE_SIZE, controller.signal)
      .then((page) => {
        if (!active) {
          return;
        }
        setConversations(page.content);
        setSidebarPage(page.page);
        setSidebarLast(page.last);
        setSidebarError(null);
        setLoadingSidebar(false);
      })
      .catch((rawError: unknown) => {
        if (!active) {
          return;
        }
        const apiError = parseApiError(rawError);
        if (apiError.isCanceled) {
          return;
        }
        setSidebarError(getUserFriendlyErrorMessage(apiError));
        setLoadingSidebar(false);
      });

    return () => {
      active = false;
      controller.abort();
    };
  }, [sidebarReloadCount]);

  // Load active conversation detail and chronological messages
  useEffect(() => {
    if (!conversationId) {
      return;
    }
    if (skipNextThreadFetchIdRef.current === conversationId) {
      skipNextThreadFetchIdRef.current = null;
      return;
    }

    let active = true;
    const controller = new AbortController();

    void Promise.all([
      conversationApi.getDetail(conversationId, controller.signal),
      conversationApi.getMessages(conversationId, 0, MESSAGES_PAGE_SIZE, controller.signal),
    ])
      .then(([detail, msgPage]) => {
        if (!active) {
          return;
        }
        setActiveConversation(detail);
        setMessages(msgPage.content);
        setSelectedCitation(null);
        setMessagesPage(msgPage.page);
        setMessagesLast(msgPage.last);
        setThreadNotFound(false);
        setThreadError(null);
        setChatError(null);
        setComposerError(null);
        setPendingQuestion(null);
        setLoadingThread(false);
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
          setThreadNotFound(true);
          setActiveConversation(null);
          setMessages([]);
          setThreadError(null);
        } else {
          setThreadError({
            message: getUserFriendlyErrorMessage(apiError),
            traceId: apiError.traceId,
          });
        }
        setLoadingThread(false);
      });

    return () => {
      active = false;
      controller.abort();
    };
  }, [conversationId, threadReloadCount]);

  const refreshSidebarQuietly = useCallback(async () => {
    try {
      const page = await conversationApi.list(0, CONVERSATIONS_PAGE_SIZE);
      setConversations(page.content);
      setSidebarPage(page.page);
      setSidebarLast(page.last);
      setSidebarError(null);
    } catch {
      // Non-blocking background sidebar refresh.
    }
  }, []);

  const refreshConversationDetailQuietly = useCallback(async (id: string) => {
    try {
      const detail = await conversationApi.getDetail(id);
      setActiveConversation(detail);
    } catch {
      // Non-blocking refresh.
    }
  }, []);

  function closeModal() {
    setManualModalOpen(false);
    if (queryNew || queryDocumentId) {
      const next = new URLSearchParams(searchParams);
      next.delete('new');
      next.delete('documentId');
      setSearchParams(next, { replace: true });
    }
  }

  function handleConversationCreated(created: Conversation) {
    closeModal();
    skipNextThreadFetchIdRef.current = created.id;
    setConversations((current) => [created, ...current.filter((item) => item.id !== created.id)]);
    setActiveConversation(created);
    setMessages([]);
    setSelectedCitation(null);
    setMessagesPage(0);
    setMessagesLast(true);
    setThreadNotFound(false);
    setThreadError(null);
    setChatError(null);
    setComposerError(null);
    setDraft('');
    setLoadingThread(false);
    navigate(`/chat/${encodeURIComponent(created.id)}`);
  }

  function handleSelectConversation(id: string) {
    closeMobileDrawer(false);
    if (id === conversationId) {
      return;
    }
    setLoadingThread(true);
    setSelectedCitation(null);
    setThreadNotFound(false);
    setThreadError(null);
    setChatError(null);
    setComposerError(null);
    setPendingQuestion(null);
    navigate(`/chat/${encodeURIComponent(id)}`);
  }

  async function handleLoadMoreSidebar() {
    if (loadingMoreSidebar || sidebarLast) {
      return;
    }
    setLoadingMoreSidebar(true);
    try {
      const next = await conversationApi.list(sidebarPage + 1, CONVERSATIONS_PAGE_SIZE);
      setConversations((current) => {
        const seen = new Set(current.map((c) => c.id));
        return [...current, ...next.content.filter((c) => !seen.has(c.id))];
      });
      setSidebarPage(next.page);
      setSidebarLast(next.last);
    } catch (rawError: unknown) {
      const apiError = parseApiError(rawError);
      if (!apiError.isCanceled) {
        showToast({
          variant: 'error',
          title: 'Could not load more conversations',
          message: getUserFriendlyErrorMessage(apiError),
        });
      }
    } finally {
      setLoadingMoreSidebar(false);
    }
  }

  async function handleLoadMoreMessages() {
    if (!conversationId || loadingMoreMessages || messagesLast) {
      return;
    }
    setLoadingMoreMessages(true);
    try {
      const next = await conversationApi.getMessages(
        conversationId,
        messagesPage + 1,
        MESSAGES_PAGE_SIZE,
      );
      setMessages((current) => {
        const seen = new Set(current.map((m) => m.id));
        return [...current, ...next.content.filter((m) => !seen.has(m.id))];
      });
      setMessagesPage(next.page);
      setMessagesLast(next.last);
    } catch (rawError: unknown) {
      const apiError = parseApiError(rawError);
      if (!apiError.isCanceled) {
        setChatError({
          variant: 'error',
          message: getUserFriendlyErrorMessage(apiError),
          traceId: apiError.traceId,
        });
      }
    } finally {
      setLoadingMoreMessages(false);
    }
  }

  async function reloadMessagesForRecovery(targetConversationId: string): Promise<ChatMessage[]> {
    const result = await fetchAllMessagesChronological(targetConversationId);
    setMessages(result.messages);
    setMessagesPage(result.page);
    setMessagesLast(result.last);
    return result.messages;
  }

  async function handleRefreshHistory() {
    if (!conversationId) {
      return;
    }
    try {
      await reloadMessagesForRecovery(conversationId);
      setChatError({
        variant: 'info',
        message: 'Conversation history refreshed. You can retry sending your question.',
        canRetry: true,
      });
    } catch (rawError: unknown) {
      const apiError = parseApiError(rawError);
      setChatError({
        variant: 'warning',
        message: getUserFriendlyErrorMessage(apiError),
        traceId: apiError.traceId,
        requiresHistoryRefresh: true,
      });
    }
  }

  async function handleSendQuestion(trimmedQuestion: string) {
    if (!conversationId || sendingRef.current) {
      return;
    }

    const previousLastId = messages.length > 0 ? messages[messages.length - 1].id : null;
    const wasDefaultTitle = activeConversation?.title === DEFAULT_CONVERSATION_TITLE;
    const controller = new AbortController();
    sendAbortRef.current = controller;
    sendingRef.current = true;

    setSending(true);
    setPendingQuestion(trimmedQuestion);
    setDraft('');
    setChatError(null);
    setComposerError(null);

    try {
      const response = await conversationApi.askQuestion(
        conversationId,
        { question: trimmedQuestion },
        controller.signal,
      );
      setPendingQuestion(null);
      setMessages((current) => [...current, response.userMessage, response.assistantMessage]);

      if (wasDefaultTitle) {
        void refreshConversationDetailQuietly(conversationId);
      }
      void refreshSidebarQuietly();
      messagesEndRef.current?.scrollIntoView?.({ behavior: 'smooth' });
    } catch (rawError: unknown) {
      const apiError = parseApiError(rawError);
      setPendingQuestion(null);

      if (apiError.isCanceled) {
        setDraft(trimmedQuestion);
        return;
      }

      if (apiError.status === 404 || apiError.errorCode === 'NOT_FOUND') {
        setThreadNotFound(true);
        setActiveConversation(null);
        setMessages([]);
        void refreshSidebarQuietly();
        return;
      }

      // Always preserve the user's draft on failure.
      setDraft(trimmedQuestion);

      if (apiError.errorCode === 'VALIDATION_FAILED') {
        const mapped = toFieldErrorMap(apiError);
        if (mapped.question) {
          setComposerError(mapped.question);
        } else {
          setChatError({
            variant: 'error',
            message: getUserFriendlyErrorMessage(apiError),
            traceId: apiError.traceId,
          });
        }
        return;
      }

      if (apiError.errorCode === 'DOCUMENT_NOT_READY') {
        setChatError({
          variant: 'warning',
          message: 'Document processing is not complete yet. Wait until it finishes before asking.',
          traceId: apiError.traceId,
          linkDocumentId: activeConversation?.documentId ?? undefined,
          linkLabel: 'View document status',
        });
        return;
      }

      if (apiError.errorCode === 'DOCUMENT_REINDEX_REQUIRED') {
        setChatError({
          variant: 'warning',
          message:
            'This document must be reprocessed with the active embedding profile before questioning.',
          traceId: apiError.traceId,
          linkDocumentId: activeConversation?.documentId ?? undefined,
          linkLabel: 'Open document to reprocess',
        });
        return;
      }

      if (apiError.errorCode === 'CONVERSATION_CONFLICT') {
        try {
          await reloadMessagesForRecovery(conversationId);
          void refreshSidebarQuietly();
        } catch {
          // Still display the conflict alert with retry.
        }
        setChatError({
          variant: 'warning',
          message:
            'Another message was processed in this conversation concurrently. History has been reloaded — you can retry sending your question.',
          traceId: apiError.traceId,
          canRetry: true,
        });
        return;
      }

      if (apiError.errorCode === 'AI_PROVIDER_TIMEOUT') {
        setChatError({
          variant: 'error',
          message: 'The AI provider timed out while generating a response. Please try again.',
          traceId: apiError.traceId,
          canRetry: true,
        });
        return;
      }

      if (apiError.errorCode === 'AI_PROVIDER_UNAVAILABLE') {
        setChatError({
          variant: 'error',
          message: 'The AI provider is temporarily unavailable. Please try again.',
          traceId: apiError.traceId,
          canRetry: true,
        });
        return;
      }

      // Ambiguous client timeout or network disconnect: reload history BEFORE allowing retry.
      if (apiError.isNetworkError || apiError.isTimeout) {
        try {
          const reloaded = await reloadMessagesForRecovery(conversationId);
          if (findRecoveredPair(reloaded, previousLastId, trimmedQuestion)) {
            setDraft('');
            if (wasDefaultTitle) {
              void refreshConversationDetailQuietly(conversationId);
            }
            void refreshSidebarQuietly();
            setChatError({
              variant: 'info',
              message:
                'Connection was interrupted, but your question and answer were saved and loaded below.',
            });
            messagesEndRef.current?.scrollIntoView?.({ behavior: 'smooth' });
            return;
          }
          setChatError({
            variant: 'warning',
            message:
              'Connection timed out or dropped before receiving a response. History was refreshed and your message was not saved — you can retry sending it.',
            traceId: apiError.traceId,
            canRetry: true,
          });
        } catch {
          setChatError({
            variant: 'warning',
            message:
              'Connection timed out or dropped and history could not be refreshed. Refresh conversation history before retrying to avoid duplicate messages.',
            traceId: apiError.traceId,
            requiresHistoryRefresh: true,
          });
        }
        return;
      }

      setChatError({
        variant: 'error',
        message: getUserFriendlyErrorMessage(apiError),
        traceId: apiError.traceId,
        canRetry: true,
      });
    } finally {
      sendAbortRef.current = null;
      sendingRef.current = false;
      setSending(false);
    }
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
      setConversations((current) => current.filter((item) => item.id !== target.id));
      showToast({
        variant: 'success',
        title: 'Conversation deleted',
        message: `"${target.title}" was deleted.`,
      });
      if (target.id === conversationId) {
        setActiveConversation(null);
        setMessages([]);
        setSelectedCitation(null);
        navigate('/chat', { replace: true });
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

  const sidebarElement = (
    <ConversationSidebar
      conversations={conversations}
      activeConversationId={conversationId}
      loading={loadingSidebar}
      loadingMore={loadingMoreSidebar}
      hasMore={!sidebarLast}
      error={sidebarError}
      onRetry={() => {
        setLoadingSidebar(true);
        setSidebarError(null);
        setSidebarReloadCount((count) => count + 1);
      }}
      onLoadMore={() => void handleLoadMoreSidebar()}
      onNewConversation={() => {
        closeMobileDrawer(false);
        setManualModalOpen(true);
      }}
      onSelectConversation={handleSelectConversation}
      onRequestDelete={(conv) => setDeleteTarget(conv)}
    />
  );

  // Resolve citation panel strictly against an existing grounded assistant message.
  const selectedMessage = selectedCitation
    ? messages.find((msg) => msg.id === selectedCitation.messageId)
    : undefined;
  const selectedMessageSources =
    selectedMessage && selectedMessage.role === 'ASSISTANT' && selectedMessage.answerFound !== false
      ? (selectedMessage.sources ?? [])
      : [];
  const activeCitationSource =
    selectedCitation && selectedMessageSources.length > 0
      ? (selectedMessageSources.find((src) => src.index === selectedCitation.source.index) ?? null)
      : null;

  const handleSelectCitation = useCallback((messageId: string, source: CitationSource) => {
    setSelectedCitation({ messageId, source });
  }, []);

  return (
    <div className="flex h-[calc(100vh-3.5rem)] min-w-0 overflow-hidden lg:h-screen">
      {/* Desktop conversation sidebar */}
      <aside
        aria-label="Conversations sidebar"
        className="hidden w-72 shrink-0 border-r border-slate-200 md:block"
      >
        {sidebarElement}
      </aside>

      {/* Mobile conversation drawer */}
      {mobileDrawerOpen && (
        <div className="fixed inset-0 z-40 flex md:hidden" role="presentation">
          <div
            aria-hidden="true"
            className="fixed inset-0 bg-slate-900/50"
            onClick={() => closeMobileDrawer(true)}
          />
          <aside
            id="mobile-conversations-drawer"
            role="dialog"
            aria-modal="true"
            aria-label="Conversations"
            className="relative z-10 flex w-72 max-w-[85vw] flex-col bg-white shadow-xl"
          >
            <button
              ref={closeDrawerButtonRef}
              type="button"
              onClick={() => closeMobileDrawer(true)}
              aria-label="Close conversations drawer"
              className="absolute top-3 right-3 rounded-lg p-1.5 text-slate-500 hover:bg-slate-100 hover:text-slate-900 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600"
            >
              <X aria-hidden="true" className="size-4" />
            </button>
            {sidebarElement}
          </aside>
        </div>
      )}

      {/* Main chat area */}
      <section className="flex min-w-0 flex-1 flex-col bg-slate-50">
        {/* Conversation header */}
        <div className="flex h-14 shrink-0 items-center justify-between gap-3 border-b border-slate-200 bg-white px-4">
          <div className="flex min-w-0 items-center gap-2">
            <button
              ref={openDrawerButtonRef}
              type="button"
              onClick={() => {
                restoreDrawerFocusRef.current = true;
                setMobileDrawerOpen(true);
              }}
              aria-label="Open conversations drawer"
              aria-expanded={mobileDrawerOpen}
              aria-controls="mobile-conversations-drawer"
              className="rounded-lg p-1.5 text-slate-600 hover:bg-slate-100 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600 md:hidden"
            >
              <PanelLeft aria-hidden="true" className="size-5" />
            </button>
            {conversationId && activeConversation ? (
              <div className="flex min-w-0 items-center gap-2">
                <h1 className="truncate text-base font-semibold text-slate-900">
                  {activeConversation.title}
                </h1>
                <Badge
                  variant={activeConversation.documentName ? 'info' : 'neutral'}
                  className="hidden shrink-0 sm:inline-flex"
                >
                  {activeConversation.documentName ?? 'All documents'}
                </Badge>
              </div>
            ) : (
              <h1 className="text-base font-semibold text-slate-900">Chat</h1>
            )}
          </div>

          <div className="flex shrink-0 items-center gap-2">
            {activeConversation && (
              <Button
                variant="ghost"
                size="sm"
                onClick={() => setDeleteTarget(activeConversation)}
                aria-label="Delete active conversation"
                className="text-rose-700 hover:bg-rose-50 hover:text-rose-800"
              >
                <Trash2 aria-hidden="true" className="size-4" />
                <span className="hidden sm:inline">Delete</span>
              </Button>
            )}
          </div>
        </div>

        {/* Thread body */}
        {!conversationId ? (
          <div className="flex flex-1 items-center justify-center p-6">
            <EmptyState
              icon={<MessageSquare aria-hidden="true" className="size-6" />}
              title="Start a conversation"
              description="Ask questions across all of your indexed PDFs or focus on a single document for page-level cited answers."
              action={
                <Button onClick={() => setManualModalOpen(true)}>
                  <Plus aria-hidden="true" className="size-4" />
                  New conversation
                </Button>
              }
            />
          </div>
        ) : threadNotFound ? (
          <div className="flex flex-1 items-center justify-center p-6">
            <EmptyState
              icon={<MessageSquare aria-hidden="true" className="size-6" />}
              title="Conversation not found"
              description="This conversation no longer exists or you do not have access to it."
              action={
                <Link
                  to="/chat"
                  className="inline-flex items-center justify-center rounded-lg bg-indigo-600 px-4 py-2 text-sm font-medium text-white shadow-sm hover:bg-indigo-700"
                >
                  Back to chat
                </Link>
              }
            />
          </div>
        ) : loadingThread ? (
          <div className="flex flex-1 items-center justify-center">
            <Spinner size="lg" label="Loading conversation…" />
          </div>
        ) : threadError ? (
          <div className="p-6">
            <Alert
              variant="error"
              title="Could not load conversation"
              traceId={threadError.traceId}
              action={
                <Button
                  variant="secondary"
                  size="sm"
                  onClick={() => {
                    setLoadingThread(true);
                    setThreadError(null);
                    setThreadReloadCount((count) => count + 1);
                  }}
                >
                  Retry
                </Button>
              }
            >
              {threadError.message}
            </Alert>
          </div>
        ) : (
          <>
            <div
              role="log"
              aria-live="polite"
              aria-relevant="additions"
              aria-label="Conversation messages"
              className="flex-1 space-y-4 overflow-y-auto px-4 py-6 sm:px-6"
            >
              {!messagesLast && (
                <div className="flex justify-center">
                  <Button
                    variant="secondary"
                    size="sm"
                    loading={loadingMoreMessages}
                    onClick={() => void handleLoadMoreMessages()}
                  >
                    Load more messages
                  </Button>
                </div>
              )}

              {messages.length === 0 && !pendingQuestion ? (
                <EmptyState
                  icon={<MessageSquare aria-hidden="true" className="size-6" />}
                  title="Ask your first question"
                  description={
                    activeConversation?.documentName
                      ? `Ask anything about "${activeConversation.documentName}". Answers include server-validated page references.`
                      : 'Ask anything across all of your ready PDFs. Answers include server-validated page references.'
                  }
                />
              ) : (
                messages.map((msg) => (
                  <MessageBubble
                    key={msg.id}
                    message={msg}
                    selectedCitationIndex={
                      selectedCitation?.messageId === msg.id ? selectedCitation.source.index : null
                    }
                    onSelectCitation={handleSelectCitation}
                  />
                ))
              )}

              {pendingQuestion && (
                <>
                  <MessageBubble
                    pending
                    message={{
                      id: 'pending-user',
                      role: 'USER',
                      content: pendingQuestion,
                      answerFound: null,
                      sources: null,
                      createdAt: new Date().toISOString(),
                    }}
                  />
                  <div
                    role="status"
                    className="flex max-w-[85%] items-center gap-2.5 rounded-2xl rounded-bl-sm border border-slate-200 bg-white px-4 py-3 text-sm text-slate-600 shadow-sm sm:max-w-[75%]"
                  >
                    <Spinner size="sm" label="Generating answer…" />
                    <span>Searching documents and generating cited answer…</span>
                  </div>
                </>
              )}

              {chatError && (
                <Alert
                  variant={chatError.variant}
                  traceId={chatError.traceId}
                  onDismiss={() => setChatError(null)}
                  action={
                    (chatError.canRetry ||
                      chatError.requiresHistoryRefresh ||
                      chatError.linkDocumentId) && (
                      <div className="flex flex-wrap items-center gap-2">
                        {chatError.requiresHistoryRefresh && (
                          <Button
                            variant="secondary"
                            size="sm"
                            onClick={() => void handleRefreshHistory()}
                          >
                            <RefreshCw aria-hidden="true" className="size-3.5" />
                            Refresh history
                          </Button>
                        )}
                        {chatError.canRetry && draft.trim().length >= 3 && !sending && (
                          <Button
                            variant="secondary"
                            size="sm"
                            onClick={() => void handleSendQuestion(draft.trim())}
                          >
                            <RotateCcw aria-hidden="true" className="size-3.5" />
                            Retry
                          </Button>
                        )}
                        {chatError.linkDocumentId && (
                          <Link
                            to={`/documents/${encodeURIComponent(chatError.linkDocumentId)}`}
                            className="inline-flex items-center rounded-lg border border-current/25 bg-white px-3 py-1.5 text-xs font-medium hover:bg-slate-50"
                          >
                            {chatError.linkLabel ?? 'View document'}
                          </Link>
                        )}
                      </div>
                    )
                  }
                >
                  {chatError.message}
                </Alert>
              )}

              <div ref={messagesEndRef} />
            </div>

            <ChatComposer
              value={draft}
              onChange={(nextValue) => {
                setDraft(nextValue);
                if (composerError) {
                  setComposerError(null);
                }
              }}
              submitting={sending}
              disabled={Boolean(chatError?.requiresHistoryRefresh)}
              externalError={composerError}
              onSubmit={handleSendQuestion}
            />
          </>
        )}
      </section>

      <CitationPanel
        source={activeCitationSource}
        sources={selectedMessageSources}
        onSelectSource={
          selectedCitation
            ? (src) => setSelectedCitation({ messageId: selectedCitation.messageId, source: src })
            : undefined
        }
        onClose={() => setSelectedCitation(null)}
      />

      <NewConversationModal
        open={modalOpen}
        initialDocumentId={queryDocumentId}
        onClose={closeModal}
        onCreated={handleConversationCreated}
      />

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
