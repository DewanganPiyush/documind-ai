import { useEffect, useId, useRef, useState, type FormEvent } from 'react';
import { Link } from 'react-router';
import * as conversationApi from '../../api/conversationApi';
import * as documentApi from '../../api/documentApi';
import { getUserFriendlyErrorMessage, parseApiError, toFieldErrorMap } from '../../api/errors';
import type { Conversation, DocumentSummary } from '../../types';
import { MAX_CONVERSATION_TITLE_LENGTH, validateConversationTitle } from '../../utils/validation';
import { Alert, Button, Spinner } from '../ui';

type ScopeChoice = 'ALL' | 'DOCUMENT';

export interface NewConversationModalProps {
  readonly open: boolean;
  readonly initialDocumentId?: string | null;
  readonly onClose: () => void;
  readonly onCreated: (conversation: Conversation) => void;
}

interface InnerFormProps {
  readonly initialDocumentId?: string | null;
  readonly onClose: () => void;
  readonly onCreated: (conversation: Conversation) => void;
}

function NewConversationForm({ initialDocumentId, onClose, onCreated }: InnerFormProps) {
  const titleId = useId();
  const titleInputId = useId();
  const titleErrorId = useId();
  const docSelectId = useId();
  const docErrorId = useId();
  const headingRef = useRef<HTMLHeadingElement>(null);

  const [scope, setScope] = useState<ScopeChoice>(() => (initialDocumentId ? 'DOCUMENT' : 'ALL'));
  const [selectedDocId, setSelectedDocId] = useState<string>(() => initialDocumentId ?? '');
  const [title, setTitle] = useState('');
  const [documents, setDocuments] = useState<readonly DocumentSummary[]>([]);
  const [loadingDocs, setLoadingDocs] = useState(true);
  const [docsError, setDocsError] = useState<string | null>(null);
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({});
  const [formError, setFormError] = useState<{
    message: string;
    traceId?: string;
    linkDocumentId?: string;
  } | null>(null);
  const [submitting, setSubmitting] = useState(false);

  const submittingRef = useRef(false);

  useEffect(() => {
    let active = true;
    const controller = new AbortController();

    void documentApi
      .list({ status: 'COMPLETED', size: 100, sort: 'createdAt,desc' }, controller.signal)
      .then((page) => {
        if (!active) {
          return;
        }
        setDocuments(page.content);
        setLoadingDocs(false);
        setDocsError(null);
      })
      .catch((rawError: unknown) => {
        if (!active) {
          return;
        }
        const apiError = parseApiError(rawError);
        if (apiError.isCanceled) {
          return;
        }
        setDocsError(getUserFriendlyErrorMessage(apiError));
        setLoadingDocs(false);
      });

    return () => {
      active = false;
      controller.abort();
    };
  }, []);

  useEffect(() => {
    const previousFocus =
      document.activeElement instanceof HTMLElement ? document.activeElement : null;
    headingRef.current?.focus();

    return () => {
      if (previousFocus && previousFocus.isConnected) {
        previousFocus.focus();
      }
    };
  }, []);

  useEffect(() => {
    const handleKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape' && !submittingRef.current) {
        onClose();
      }
    };
    window.addEventListener('keydown', handleKeyDown);
    return () => window.removeEventListener('keydown', handleKeyDown);
  }, [onClose]);

  const readyDocuments = documents.filter((doc) => !doc.reindexRequired);
  const reindexDocuments = documents.filter((doc) => doc.reindexRequired);
  const preselectedReindexDoc = initialDocumentId
    ? reindexDocuments.find((doc) => doc.id === initialDocumentId)
    : undefined;

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (submittingRef.current) {
      return;
    }

    const nextFieldErrors: Record<string, string> = {};
    const titleError = validateConversationTitle(title);
    if (titleError) {
      nextFieldErrors.title = titleError;
    }
    if (scope === 'DOCUMENT' && !selectedDocId) {
      nextFieldErrors.documentId = 'Please choose a ready document.';
    }

    setFieldErrors(nextFieldErrors);
    setFormError(null);

    if (Object.keys(nextFieldErrors).length > 0) {
      return;
    }

    submittingRef.current = true;
    setSubmitting(true);
    try {
      const trimmedTitle = title.trim();
      const created = await conversationApi.create({
        title: trimmedTitle.length > 0 ? trimmedTitle : undefined,
        documentId: scope === 'DOCUMENT' ? selectedDocId : null,
      });
      onCreated(created);
    } catch (rawError: unknown) {
      const apiError = parseApiError(rawError);
      if (apiError.isCanceled) {
        return;
      }
      if (apiError.errorCode === 'DOCUMENT_NOT_READY') {
        setFormError({
          message: 'This document is not ready for questioning yet. Wait for processing to finish.',
          traceId: apiError.traceId,
          linkDocumentId: scope === 'DOCUMENT' ? selectedDocId : undefined,
        });
        return;
      }
      if (apiError.errorCode === 'DOCUMENT_REINDEX_REQUIRED') {
        setFormError({
          message:
            'This document must be reprocessed with the active embedding profile before starting a chat.',
          traceId: apiError.traceId,
          linkDocumentId: scope === 'DOCUMENT' ? selectedDocId : undefined,
        });
        return;
      }
      const mapped = toFieldErrorMap(apiError);
      setFieldErrors(mapped);
      if (Object.keys(mapped).length === 0) {
        setFormError({
          message: getUserFriendlyErrorMessage(apiError),
          traceId: apiError.traceId,
        });
      }
    } finally {
      submittingRef.current = false;
      setSubmitting(false);
    }
  }

  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center p-4" role="presentation">
      <div
        aria-hidden="true"
        className="fixed inset-0 bg-slate-900/50 backdrop-blur-[1px]"
        onClick={() => {
          if (!submitting) {
            onClose();
          }
        }}
      />
      <div
        role="dialog"
        aria-modal="true"
        aria-labelledby={titleId}
        className="relative z-10 w-full max-w-lg rounded-xl border border-slate-200 bg-white p-6 shadow-xl"
      >
        <h2
          ref={headingRef}
          id={titleId}
          tabIndex={-1}
          className="text-lg font-semibold text-slate-900 focus:outline-none"
        >
          New conversation
        </h2>
        <p className="mt-1 text-sm text-slate-600">
          Choose whether to search all of your indexed documents or focus on a single PDF.
        </p>

        <form onSubmit={(e) => void handleSubmit(e)} noValidate className="mt-5 space-y-4">
          {formError && (
            <Alert
              variant="error"
              traceId={formError.traceId}
              action={
                formError.linkDocumentId ? (
                  <Link
                    to={`/documents/${encodeURIComponent(formError.linkDocumentId)}`}
                    className="text-xs font-medium underline"
                    onClick={onClose}
                  >
                    Open document details
                  </Link>
                ) : undefined
              }
            >
              {formError.message}
            </Alert>
          )}

          <fieldset className="space-y-2">
            <legend className="text-sm font-medium text-slate-700">Search scope</legend>
            <label className="flex cursor-pointer items-start gap-2.5 rounded-lg border border-slate-200 p-3 hover:bg-slate-50">
              <input
                type="radio"
                name="conversation-scope"
                value="ALL"
                checked={scope === 'ALL'}
                onChange={() => setScope('ALL')}
                disabled={submitting}
                className="mt-0.5"
              />
              <span>
                <span className="block text-sm font-medium text-slate-900">All my documents</span>
                <span className="block text-xs text-slate-500">
                  Retrieve relevant passages across all of your ready PDFs.
                </span>
              </span>
            </label>
            <label className="flex cursor-pointer items-start gap-2.5 rounded-lg border border-slate-200 p-3 hover:bg-slate-50">
              <input
                type="radio"
                name="conversation-scope"
                value="DOCUMENT"
                checked={scope === 'DOCUMENT'}
                onChange={() => setScope('DOCUMENT')}
                disabled={submitting}
                className="mt-0.5"
              />
              <span>
                <span className="block text-sm font-medium text-slate-900">Specific document</span>
                <span className="block text-xs text-slate-500">
                  Restrict answers and citations to one completed PDF.
                </span>
              </span>
            </label>
          </fieldset>

          {scope === 'DOCUMENT' && (
            <div className="space-y-2">
              <label htmlFor={docSelectId} className="block text-sm font-medium text-slate-700">
                Document
              </label>
              {loadingDocs ? (
                <div className="flex items-center gap-2 py-2 text-xs text-slate-500">
                  <Spinner size="sm" label="Loading documents…" />
                  <span>Loading ready documents…</span>
                </div>
              ) : docsError ? (
                <Alert variant="error">{docsError}</Alert>
              ) : readyDocuments.length === 0 ? (
                <Alert variant="warning">
                  No ready documents are available for chat yet.{' '}
                  <Link to="/documents/upload" className="font-medium underline" onClick={onClose}>
                    Upload a PDF
                  </Link>{' '}
                  or reprocess an outdated document.
                </Alert>
              ) : (
                <select
                  id={docSelectId}
                  value={selectedDocId}
                  onChange={(e) => setSelectedDocId(e.target.value)}
                  aria-invalid={Boolean(fieldErrors.documentId)}
                  aria-describedby={fieldErrors.documentId ? docErrorId : undefined}
                  disabled={submitting}
                  className="block w-full rounded-lg border border-slate-300 bg-white px-3 py-2 text-sm text-slate-900 shadow-sm focus:border-indigo-600 focus:outline-2 focus:outline-offset-0 focus:outline-indigo-600"
                >
                  <option value="">Select a document…</option>
                  {readyDocuments.map((doc) => (
                    <option key={doc.id} value={doc.id}>
                      {doc.originalFilename}
                    </option>
                  ))}
                  {reindexDocuments.map((doc) => (
                    <option key={doc.id} value={doc.id} disabled>
                      {doc.originalFilename} (reindex required — unavailable)
                    </option>
                  ))}
                </select>
              )}
              {fieldErrors.documentId && (
                <p id={docErrorId} className="text-xs text-rose-700">
                  {fieldErrors.documentId}
                </p>
              )}

              {preselectedReindexDoc && (
                <Alert variant="warning">
                  <strong>{preselectedReindexDoc.originalFilename}</strong> requires reindexing
                  before it can be used in chat.{' '}
                  <Link
                    to={`/documents/${encodeURIComponent(preselectedReindexDoc.id)}`}
                    className="font-medium underline"
                    onClick={onClose}
                  >
                    Reprocess document
                  </Link>
                </Alert>
              )}

              {!preselectedReindexDoc && reindexDocuments.length > 0 && (
                <div className="rounded-lg border border-amber-200 bg-amber-50 p-2.5 text-xs text-amber-900">
                  <p className="font-medium">Unavailable (reindex required):</p>
                  <ul className="mt-1 space-y-1">
                    {reindexDocuments.map((doc) => (
                      <li key={doc.id} className="flex flex-wrap items-center justify-between gap-2">
                        <span className="truncate">{doc.originalFilename}</span>
                        <Link
                          to={`/documents/${encodeURIComponent(doc.id)}`}
                          className="shrink-0 font-medium underline"
                          onClick={onClose}
                        >
                          Reprocess
                        </Link>
                      </li>
                    ))}
                  </ul>
                </div>
              )}
            </div>
          )}

          <div>
            <label htmlFor={titleInputId} className="block text-sm font-medium text-slate-700">
              Title <span className="font-normal text-slate-400">(optional)</span>
            </label>
            <input
              id={titleInputId}
              type="text"
              value={title}
              onChange={(e) => setTitle(e.target.value)}
              placeholder="Leave blank to title from your first question"
              aria-invalid={Boolean(fieldErrors.title)}
              aria-describedby={fieldErrors.title ? titleErrorId : undefined}
              disabled={submitting}
              className="mt-1 block w-full rounded-lg border border-slate-300 bg-white px-3 py-2 text-sm text-slate-900 shadow-sm focus:border-indigo-600 focus:outline-2 focus:outline-offset-0 focus:outline-indigo-600 disabled:bg-slate-100"
            />
            {fieldErrors.title ? (
              <p id={titleErrorId} className="mt-1 text-xs text-rose-700">
                {fieldErrors.title}
              </p>
            ) : (
              title.length > 160 && (
                <p className="mt-1 text-xs text-slate-500">
                  {title.length} / {MAX_CONVERSATION_TITLE_LENGTH}
                </p>
              )
            )}
          </div>

          <div className="flex flex-wrap justify-end gap-2 pt-2">
            <Button variant="secondary" disabled={submitting} onClick={onClose}>
              Cancel
            </Button>
            <Button type="submit" loading={submitting}>
              Create conversation
            </Button>
          </div>
        </form>
      </div>
    </div>
  );
}

export function NewConversationModal({
  open,
  initialDocumentId,
  onClose,
  onCreated,
}: NewConversationModalProps) {
  if (!open) {
    return null;
  }
  return (
    <NewConversationForm
      key={initialDocumentId ?? 'all'}
      initialDocumentId={initialDocumentId}
      onClose={onClose}
      onCreated={onCreated}
    />
  );
}
