import { Upload } from 'lucide-react';
import { useId, useRef, useState, type ChangeEvent, type DragEvent } from 'react';
import { Button } from '../ui';

export interface PdfDropzoneProps {
  readonly disabled?: boolean;
  readonly onFileSelect: (file: File) => void;
}

export function PdfDropzone({ disabled = false, onFileSelect }: PdfDropzoneProps) {
  const inputId = useId();
  const inputRef = useRef<HTMLInputElement>(null);
  const [dragging, setDragging] = useState(false);

  function handleDragOver(event: DragEvent<HTMLDivElement>) {
    event.preventDefault();
    if (!disabled) {
      setDragging(true);
    }
  }

  function handleDragLeave(event: DragEvent<HTMLDivElement>) {
    event.preventDefault();
    setDragging(false);
  }

  function handleDrop(event: DragEvent<HTMLDivElement>) {
    event.preventDefault();
    setDragging(false);
    if (disabled) {
      return;
    }
    const droppedFile = event.dataTransfer.files?.[0];
    if (droppedFile) {
      onFileSelect(droppedFile);
    }
  }

  function handleChange(event: ChangeEvent<HTMLInputElement>) {
    const selectedFile = event.target.files?.[0];
    if (selectedFile) {
      onFileSelect(selectedFile);
    }
    // Reset input so re-selecting the same file after fixing/clearing triggers onChange.
    event.target.value = '';
  }

  return (
    <div
      onDragOver={handleDragOver}
      onDragLeave={handleDragLeave}
      onDrop={handleDrop}
      className={`flex flex-col items-center justify-center rounded-xl border-2 border-dashed px-6 py-10 text-center transition-colors sm:py-12 ${
        dragging
          ? 'border-indigo-500 bg-indigo-50/70'
          : 'border-slate-300 bg-slate-50/70 hover:border-slate-400'
      } ${disabled ? 'opacity-60' : ''}`.trim()}
    >
      <span className="flex size-12 items-center justify-center rounded-xl bg-white text-indigo-600 shadow-sm ring-1 ring-slate-200">
        <Upload aria-hidden="true" className="size-6" />
      </span>
      <p className="mt-4 text-sm font-medium text-slate-900">
        Drag and drop your PDF here, or choose a file
      </p>
      <p className="mt-1 text-xs text-slate-500">PDF files only (.pdf), maximum size 20 MB</p>

      <input
        ref={inputRef}
        id={inputId}
        type="file"
        accept=".pdf,application/pdf"
        disabled={disabled}
        onChange={handleChange}
        className="sr-only"
      />
      <Button
        variant="secondary"
        size="sm"
        disabled={disabled}
        className="mt-4"
        onClick={() => inputRef.current?.click()}
      >
        Choose PDF file
      </Button>
    </div>
  );
}
