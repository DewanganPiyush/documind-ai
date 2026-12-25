import { fireEvent, render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { describe, expect, it, vi } from 'vitest';
import { AppShell } from './AppShell';

describe('AppShell', () => {
  it('renders navigation links, user summary, and mobile drawer toggle with Escape close', () => {
    const onLogout = vi.fn();

    render(
      <MemoryRouter initialEntries={['/documents']}>
        <AppShell
          user={{
            id: 'u1',
            fullName: 'Jane Doe',
            email: 'jane@example.com',
            role: 'USER',
          }}
          onLogout={onLogout}
        >
          <h1>Documents Content</h1>
        </AppShell>
      </MemoryRouter>,
    );

    expect(screen.getByRole('heading', { name: 'Documents Content' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Documents' })).toBeInTheDocument();
    expect(screen.getByText('Jane Doe')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Open navigation menu' }));
    const drawer = screen.getByRole('dialog', { name: 'Navigation' });
    expect(drawer).toBeInTheDocument();
    expect(within(drawer).getByRole('link', { name: 'Chat' })).toBeInTheDocument();

    fireEvent.keyDown(window, { key: 'Escape' });
    expect(screen.queryByRole('dialog', { name: 'Navigation' })).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Sign out' }));
    expect(onLogout).toHaveBeenCalledTimes(1);
  });
});
