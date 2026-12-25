import { fireEvent, render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { validatePdfFileMeta } from '../../utils/validation';
import { PdfDropzone } from './PdfDropzone';

describe('PdfDropzone', () => {
  it('opens the hidden PDF file input via button click, selects a file, and resets input value', () => {
    const onFileSelect = vi.fn();
    const { container } = render(<PdfDropzone onFileSelect={onFileSelect} />);

    const input = container.querySelector('input[type="file"]') as HTMLInputElement;
    expect(input).toHaveAttribute('accept', '.pdf,application/pdf');

    const clickSpy = vi.spyOn(input, 'click');
    fireEvent.click(screen.getByRole('button', { name: 'Choose PDF file' }));
    expect(clickSpy).toHaveBeenCalledTimes(1);

    const pdf = new File(['%PDF-1.4'], 'report.pdf', { type: 'application/pdf' });
    fireEvent.change(input, { target: { files: [pdf] } });
    expect(onFileSelect).toHaveBeenCalledWith(pdf);
    expect(input.value).toBe('');
  });

  it('handles dragOver, dragLeave, and drop events', () => {
    const onFileSelect = vi.fn();
    render(<PdfDropzone onFileSelect={onFileSelect} />);

    const dropzone = screen.getByText('Drag and drop your PDF here, or choose a file').parentElement!;
    expect(dropzone).toHaveClass('border-slate-300');

    const dragOverEvent = new Event('dragover', { bubbles: true, cancelable: true });
    fireEvent(dropzone, dragOverEvent);
    expect(dragOverEvent.defaultPrevented).toBe(true);
    expect(dropzone).toHaveClass('border-indigo-500');

    fireEvent.dragLeave(dropzone);
    expect(dropzone).toHaveClass('border-slate-300');

    const dropped = new File(['%PDF-1.4'], 'dropped.pdf', { type: 'application/pdf' });
    fireEvent.drop(dropzone, { dataTransfer: { files: [dropped] } });
    expect(onFileSelect).toHaveBeenCalledWith(dropped);
  });

  it('blocks file picking, highlighting, and drops when disabled', () => {
    const onFileSelect = vi.fn();
    const { container } = render(<PdfDropzone disabled={true} onFileSelect={onFileSelect} />);

    const input = container.querySelector('input[type="file"]') as HTMLInputElement;
    const button = screen.getByRole('button', { name: 'Choose PDF file' });
    const dropzone = screen.getByText('Drag and drop your PDF here, or choose a file').parentElement!;

    expect(input).toBeDisabled();
    expect(button).toBeDisabled();

    fireEvent.dragOver(dropzone);
    expect(dropzone).not.toHaveClass('border-indigo-500');

    const dropped = new File(['%PDF-1.4'], 'blocked.pdf', { type: 'application/pdf' });
    fireEvent.drop(dropzone, { dataTransfer: { files: [dropped] } });
    expect(onFileSelect).not.toHaveBeenCalled();
  });

  it('ignores empty file selections and delegates non-PDF files for caller validation', () => {
    const onFileSelect = vi.fn();
    const { container } = render(<PdfDropzone onFileSelect={onFileSelect} />);

    const input = container.querySelector('input[type="file"]') as HTMLInputElement;
    const dropzone = screen.getByText('Drag and drop your PDF here, or choose a file').parentElement!;

    fireEvent.drop(dropzone, { dataTransfer: { files: [] } });
    fireEvent.change(input, { target: { files: [] } });
    expect(onFileSelect).not.toHaveBeenCalled();

    const nonPdf = new File(['plain text'], 'notes.txt', { type: 'text/plain' });
    fireEvent.drop(dropzone, { dataTransfer: { files: [nonPdf] } });
    expect(onFileSelect).toHaveBeenCalledWith(nonPdf);
    expect(validatePdfFileMeta(nonPdf)).toBe('Only PDF files (.pdf) are supported.');
  });
});
