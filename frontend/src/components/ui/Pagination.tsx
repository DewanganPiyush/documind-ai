import { ChevronLeft, ChevronRight } from 'lucide-react';
import { Button } from './Button';

export interface PaginationProps {
  readonly page: number;
  readonly totalPages: number;
  readonly totalElements: number;
  readonly onPageChange: (nextPage: number) => void;
  readonly disabled?: boolean;
  readonly className?: string;
}

export function Pagination({
  page,
  totalPages,
  totalElements,
  onPageChange,
  disabled = false,
  className = '',
}: PaginationProps) {
  if (totalPages <= 1) {
    return null;
  }

  const canGoPrev = page > 0 && !disabled;
  const canGoNext = page + 1 < totalPages && !disabled;

  return (
    <nav
      aria-label="Pagination"
      className={`flex flex-wrap items-center justify-between gap-3 border-t border-slate-200 pt-4 ${className}`.trim()}
    >
      <p className="text-sm text-slate-600">
        Page <span className="font-medium text-slate-900">{page + 1}</span> of{' '}
        <span className="font-medium text-slate-900">{totalPages}</span> ({totalElements} total)
      </p>
      <div className="flex items-center gap-2">
        <Button
          variant="secondary"
          size="sm"
          disabled={!canGoPrev}
          onClick={() => onPageChange(page - 1)}
        >
          <ChevronLeft aria-hidden="true" className="size-4" />
          Previous
        </Button>
        <Button
          variant="secondary"
          size="sm"
          disabled={!canGoNext}
          onClick={() => onPageChange(page + 1)}
        >
          Next
          <ChevronRight aria-hidden="true" className="size-4" />
        </Button>
      </div>
    </nav>
  );
}
