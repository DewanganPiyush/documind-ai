import { fireEvent, render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { Pagination } from './Pagination';

describe('Pagination', () => {
  it('hides itself when there is only one page', () => {
    const { container } = render(
      <Pagination page={0} totalPages={1} totalElements={5} onPageChange={vi.fn()} />,
    );
    expect(container).toBeEmptyDOMElement();
  });

  it('calls onPageChange with adjacent page indices and disables bounds', () => {
    const onPageChange = vi.fn();
    const { rerender } = render(
      <Pagination page={0} totalPages={3} totalElements={42} onPageChange={onPageChange} />,
    );

    expect(screen.getByRole('button', { name: 'Previous' })).toBeDisabled();
    fireEvent.click(screen.getByRole('button', { name: 'Next' }));
    expect(onPageChange).toHaveBeenCalledWith(1);

    rerender(
      <Pagination page={2} totalPages={3} totalElements={42} onPageChange={onPageChange} />,
    );
    expect(screen.getByRole('button', { name: 'Next' })).toBeDisabled();
    fireEvent.click(screen.getByRole('button', { name: 'Previous' }));
    expect(onPageChange).toHaveBeenCalledWith(1);
  });
});
