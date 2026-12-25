import { ArrowLeft, FileText, RotateCcw, Upload, X } from 'lucide-react';
import { useEffect, useRef, useState } from 'react';
import { Link, useNavigate } from 'react-router';
import * as documentApi from '../api/documentApi';
import { getUserFriendlyErrorMessage, parseApiError } from '../api/errors';
import { PdfDropzone } from '../components/documents/PdfDropzone';
import { Alert, Button, Card, CardContent } from '../components/ui';
import { useToast } from '../hooks/useToast';
import { formatBytes } from '../utils/format';
import { hasPdfMagicBytes, validatePdfFileMeta } from '../utils/validation';

interface UploadFailureState {
  readonly variant: 'error' | 'warning' | 'info';
  readonly title: string;
  readonly message: string;
  readonly traceId?: string;
  readonly existingDocumentId?: string;
  readonly canRetry?: boolean;
  readonly showDocumentsLink?: boolean;
}

export function DocumentUploadPage() {
  const navigate = useNavigate();
  const { showToast } = useToast();

  const [selectedFile, setSelectedFile] = useState<File | null>(null);
  const [validating, setValidating] = useState(false);
  const [uploading, setUploading] = useState(false);
  const [progress, setProgress] = useState(0);
  const [feedback, setFeedback] = useState<UploadFailureState | null>(null);

  const abortControllerRef = useRef<AbortController | null>(null);
  const uploadingRef = useRef(false);

  useEffect(() => {
    return () => {
      abortControllerRef.current?.abort();
    };
  }, []);

  async function handleFileSelect(file: File) {
    setFeedback(null);
    setProgress(0);

    const metaError = validatePdfFileMeta(file);
    if (metaError) {
      setSelectedFile(null);
      setFeedback({
        variant: 'error',
        title: 'Invalid file',
        message: metaError,
      });
      return;
    }

    setValidating(true);
    try {
      const hasSignature = await hasPdfMagicBytes(file);
      if (!hasSignature) {
        setSelectedFile(null);
        setFeedback({
          variant: 'error',
          title: 'Invalid PDF file',
          message: 'The selected file does not start with a valid PDF header (%PDF-).',
        });
        return;
      }
      setSelectedFile(file);
    } catch {
      setSelectedFile(null);
      setFeedback({
        variant: 'error',
        title: 'Could not read file',
        message: 'Unable to inspect the selected file. Please choose another PDF.',
      });
    } finally {
      setValidating(false);
    }
  }

  function handleClear() {
    if (uploadingRef.current) {
      return;
    }
    setSelectedFile(null);
    setFeedback(null);
    setProgress(0);
  }

  function handleCancelUpload() {
    abortControllerRef.current?.abort();
  }

  async function handleUpload() {
    if (!selectedFile || uploadingRef.current) {
      return;
    }

    const controller = new AbortController();
    abortControllerRef.current = controller;
    uploadingRef.current = true;
    setUploading(true);
    setProgress(0);
    setFeedback(null);

    try {
      const uploaded = await documentApi.upload(
        selectedFile,
        (percent) => setProgress(percent),
        controller.signal,
      );
      showToast({
        variant: 'success',
        title: 'PDF uploaded',
        message: `${uploaded.originalFilename} is queued for processing.`,
      });
      navigate(`/documents/${encodeURIComponent(uploaded.id)}`);
    } catch (rawError: unknown) {
      const apiError = parseApiError(rawError);
      if (apiError.isCanceled) {
        setFeedback({
          variant: 'info',
          title: 'Upload canceled',
          message: 'The upload was canceled before completing.',
          canRetry: true,
        });
        return;
      }

      if (apiError.errorCode === 'INVALID_FILE') {
        setFeedback({
          variant: 'error',
          title: 'Invalid PDF file',
          message: apiError.detail || 'The uploaded file is not a valid PDF.',
          traceId: apiError.traceId,
        });
        return;
      }

      if (apiError.status === 413 || apiError.errorCode === 'FILE_TOO_LARGE') {
        setFeedback({
          variant: 'error',
          title: 'File too large',
          message: 'The uploaded file exceeds the maximum allowed size of 20 MB.',
          traceId: apiError.traceId,
        });
        return;
      }

      if (apiError.errorCode === 'DUPLICATE_DOCUMENT') {
        setFeedback({
          variant: 'warning',
          title: 'Duplicate document',
          message: 'This exact PDF has already been uploaded to your account.',
          traceId: apiError.traceId,
          existingDocumentId: apiError.existingDocumentId,
        });
        return;
      }

      if (apiError.errorCode === 'UPLOAD_FAILED') {
        setFeedback({
          variant: 'error',
          title: 'Upload failed',
          message: 'The upload could not be completed. Please try again.',
          traceId: apiError.traceId,
          canRetry: true,
        });
        return;
      }

      if (apiError.errorCode === 'UPLOAD_OUTCOME_UNKNOWN') {
        setFeedback({
          variant: 'warning',
          title: 'Upload status could not be confirmed',
          message:
            'The server could not confirm whether this upload finished. Check your documents list before uploading again, or retry safely.',
          traceId: apiError.traceId,
          canRetry: true,
          showDocumentsLink: true,
        });
        return;
      }

      setFeedback({
        variant: 'error',
        title: 'Upload error',
        message: getUserFriendlyErrorMessage(apiError),
        traceId: apiError.traceId,
        canRetry: true,
      });
    } finally {
      abortControllerRef.current = null;
      uploadingRef.current = false;
      setUploading(false);
    }
  }

  return (
    <div className="mx-auto max-w-3xl space-y-6 px-4 py-8 sm:px-6 lg:px-8">
      <div>
        <Link
          to="/documents"
          className="inline-flex items-center gap-1.5 rounded text-sm font-medium text-slate-600 hover:text-slate-900 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600"
        >
          <ArrowLeft aria-hidden="true" className="size-4" />
          Back to documents
        </Link>
        <h1 className="mt-3 text-2xl font-semibold tracking-tight text-slate-900">Upload PDF</h1>
        <p className="mt-1 text-sm text-slate-600">
          Add a PDF document (up to 20 MB). Processing runs asynchronously after upload.
        </p>
      </div>

      <Card>
        <CardContent className="space-y-5">
          {feedback && (
            <Alert
              variant={feedback.variant}
              title={feedback.title}
              traceId={feedback.traceId}
              action={
                (feedback.existingDocumentId || feedback.showDocumentsLink || feedback.canRetry) && (
                  <div className="flex flex-wrap items-center gap-2">
                    {feedback.existingDocumentId && (
                      <Link
                        to={`/documents/${encodeURIComponent(feedback.existingDocumentId)}`}
                        className="inline-flex items-center justify-center rounded-lg border border-amber-300 bg-white px-3 py-1.5 text-xs font-medium text-amber-900 hover:bg-amber-50"
                      >
                        View existing document
                      </Link>
                    )}
                    {feedback.showDocumentsLink && (
                      <Link
                        to="/documents"
                        className="inline-flex items-center justify-center rounded-lg border border-amber-300 bg-white px-3 py-1.5 text-xs font-medium text-amber-900 hover:bg-amber-50"
                      >
                        Go to documents
                      </Link>
                    )}
                    {feedback.canRetry && selectedFile && !uploading && (
                      <Button variant="secondary" size="sm" onClick={() => void handleUpload()}>
                        <RotateCcw aria-hidden="true" className="size-3.5" />
                        Retry upload
                      </Button>
                    )}
                  </div>
                )
              }
            >
              {feedback.message}
            </Alert>
          )}

          <PdfDropzone
            disabled={validating || uploading}
            onFileSelect={(file) => void handleFileSelect(file)}
          />

          {validating && (
            <p role="status" className="text-sm text-slate-600">
              Checking PDF header…
            </p>
          )}

          {selectedFile && (
            <div className="rounded-xl border border-slate-200 bg-slate-50 p-4">
              <div className="flex flex-wrap items-center justify-between gap-3">
                <div className="flex min-w-0 items-center gap-3">
                  <span className="flex size-9 shrink-0 items-center justify-center rounded-lg bg-indigo-100 text-indigo-700">
                    <FileText aria-hidden="true" className="size-4" />
                  </span>
                  <div className="min-w-0">
                    <p className="truncate text-sm font-medium text-slate-900">
                      {selectedFile.name}
                    </p>
                    <p className="text-xs text-slate-500">{formatBytes(selectedFile.size)}</p>
                  </div>
                </div>
                {!uploading && (
                  <button
                    type="button"
                    onClick={handleClear}
                    aria-label="Remove selected file"
                    className="rounded-lg p-1.5 text-slate-500 hover:bg-slate-200 hover:text-slate-800 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600"
                  >
                    <X aria-hidden="true" className="size-4" />
                  </button>
                )}
              </div>

              {uploading && (
                <div className="mt-4 space-y-2">
                  <div className="flex items-center justify-between text-xs text-slate-600">
                    <span>Uploading…</span>
                    <span>{progress}%</span>
                  </div>
                  <progress
                    className="documind-progress w-full"
                    value={progress}
                    max={100}
                    aria-label="Upload progress"
                  />
                </div>
              )}

              <div className="mt-4 flex flex-wrap items-center gap-2">
                {uploading ? (
                  <Button variant="secondary" onClick={handleCancelUpload}>
                    Cancel upload
                  </Button>
                ) : (
                  <Button onClick={() => void handleUpload()}>
                    <Upload aria-hidden="true" className="size-4" />
                    Upload PDF
                  </Button>
                )}
              </div>
            </div>
          )}
        </CardContent>
      </Card>
    </div>
  );
}
