import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import * as documentApi from '../api/documentApi';
import { ApiError } from '../api/errors';
import { ToastProvider } from '../components/ui';
import { MAX_PDF_SIZE_BYTES } from '../utils/validation';
import { DocumentUploadPage } from './DocumentUploadPage';

vi.mock('../api/documentApi');

function makePdfFile(name = 'policy.pdf', content = '%PDF-1.7\nhello world'): File {
  return new File([content], name, { type: 'application/pdf' });
}

function renderUploadPage() {
  return render(
    <MemoryRouter initialEntries={['/documents/upload']}>
      <ToastProvider>
        <Routes>
          <Route path="/documents/upload" element={<DocumentUploadPage />} />
          <Route path="/documents" element={<div>DocumentsListTarget</div>} />
          <Route path="/documents/:documentId" element={<div>DocumentDetailTarget</div>} />
        </Routes>
      </ToastProvider>
    </MemoryRouter>,
  );
}

describe('DocumentUploadPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('rejects empty, invalid magic-byte, and oversized files before uploading', async () => {
    const { container } = renderUploadPage();
    const input = container.querySelector('input[type="file"]') as HTMLInputElement;

    fireEvent.change(input, {
      target: { files: [new File([], 'empty.pdf', { type: 'application/pdf' })] },
    });
    expect(await screen.findByText('The selected file is empty.')).toBeInTheDocument();

    const oversized = makePdfFile('huge.pdf');
    Object.defineProperty(oversized, 'size', { value: MAX_PDF_SIZE_BYTES + 1 });
    fireEvent.change(input, { target: { files: [oversized] } });
    expect(
      await screen.findByText('The file exceeds the maximum allowed size of 20 MB.'),
    ).toBeInTheDocument();

    fireEvent.change(input, {
      target: { files: [makePdfFile('fake.pdf', 'PLAIN TEXT NOT PDF')] },
    });
    expect(
      await screen.findByText('The selected file does not start with a valid PDF header (%PDF-).'),
    ).toBeInTheDocument();
    expect(documentApi.upload).not.toHaveBeenCalled();
  });

  it('uploads a valid PDF with progress updates, toast, and navigation on 202', async () => {
    let finishUpload: (() => void) | undefined;
    vi.mocked(documentApi.upload).mockImplementation((file, onProgress) => {
      onProgress?.(45);
      return new Promise((resolve) => {
        finishUpload = () =>
          resolve({
            id: 'doc-123',
            originalFilename: file.name,
            sizeBytes: file.size,
            status: 'UPLOADED',
            createdAt: '2026-12-26T00:00:00Z',
          });
      });
    });

    const { container } = renderUploadPage();
    const input = container.querySelector('input[type="file"]') as HTMLInputElement;
    fireEvent.change(input, { target: { files: [makePdfFile('employee.pdf')] } });

    expect(await screen.findByText('employee.pdf')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Upload PDF' }));

    expect(await screen.findByRole('progressbar', { name: 'Upload progress' })).toHaveAttribute(
      'value',
      '45',
    );
    expect(screen.getByText('45%')).toBeInTheDocument();

    finishUpload?.();
    await waitFor(() => expect(screen.getByText('DocumentDetailTarget')).toBeInTheDocument());
    expect(screen.getByText('PDF uploaded')).toBeInTheDocument();
  });

  it('supports canceling an in-flight upload via AbortController', async () => {
    vi.mocked(documentApi.upload).mockImplementation((_file, _onProgress, signal) => {
      return new Promise((_resolve, reject) => {
        signal?.addEventListener('abort', () => {
          reject(
            new ApiError({
              status: null,
              errorCode: 'REQUEST_CANCELED',
              title: 'Canceled',
              detail: 'Canceled',
              isCanceled: true,
            }),
          );
        });
      });
    });

    const { container } = renderUploadPage();
    const input = container.querySelector('input[type="file"]') as HTMLInputElement;
    fireEvent.change(input, { target: { files: [makePdfFile()] } });

    await screen.findByText('policy.pdf');
    fireEvent.click(screen.getByRole('button', { name: 'Upload PDF' }));
    fireEvent.click(await screen.findByRole('button', { name: 'Cancel upload' }));

    expect(await screen.findByText('Upload canceled')).toBeInTheDocument();
  });

  it('handles DUPLICATE_DOCUMENT, FILE_TOO_LARGE, UPLOAD_FAILED, UPLOAD_OUTCOME_UNKNOWN, and retry', async () => {
    vi.mocked(documentApi.upload)
      .mockRejectedValueOnce(
        new ApiError({
          status: 409,
          errorCode: 'DUPLICATE_DOCUMENT',
          title: 'Conflict',
          detail: 'Duplicate',
          existingDocumentId: 'existing-77',
        }),
      )
      .mockRejectedValueOnce(
        new ApiError({
          status: 413,
          errorCode: 'FILE_TOO_LARGE',
          title: 'Content Too Large',
          detail: 'Too large',
        }),
      )
      .mockRejectedValueOnce(
        new ApiError({
          status: 503,
          errorCode: 'UPLOAD_FAILED',
          title: 'Service Unavailable',
          detail: 'Failed',
        }),
      )
      .mockRejectedValueOnce(
        new ApiError({
          status: 503,
          errorCode: 'UPLOAD_OUTCOME_UNKNOWN',
          title: 'Service Unavailable',
          detail: 'Unknown',
        }),
      )
      .mockResolvedValueOnce({
        id: 'doc-retry',
        originalFilename: 'policy.pdf',
        sizeBytes: 100,
        status: 'UPLOADED',
        createdAt: '2026-12-26T00:00:00Z',
      });

    const { container } = renderUploadPage();
    const input = container.querySelector('input[type="file"]') as HTMLInputElement;
    fireEvent.change(input, { target: { files: [makePdfFile()] } });
    await screen.findByText('policy.pdf');

    // 409 DUPLICATE_DOCUMENT
    fireEvent.click(screen.getByRole('button', { name: 'Upload PDF' }));
    expect(await screen.findByRole('link', { name: 'View existing document' })).toHaveAttribute(
      'href',
      '/documents/existing-77',
    );

    // 413 FILE_TOO_LARGE
    fireEvent.click(screen.getByRole('button', { name: 'Upload PDF' }));
    expect(await screen.findByText('File too large')).toBeInTheDocument();

    // 503 UPLOAD_FAILED
    fireEvent.click(screen.getByRole('button', { name: 'Upload PDF' }));
    expect(await screen.findByText('Upload failed')).toBeInTheDocument();

    // 503 UPLOAD_OUTCOME_UNKNOWN
    fireEvent.click(screen.getByRole('button', { name: 'Retry upload' }));
    expect(await screen.findByText('Upload status could not be confirmed')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Go to documents' })).toHaveAttribute(
      'href',
      '/documents',
    );

    // Retry succeeds
    fireEvent.click(screen.getByRole('button', { name: 'Retry upload' }));
    await waitFor(() => expect(screen.getByText('DocumentDetailTarget')).toBeInTheDocument());
  });
});
