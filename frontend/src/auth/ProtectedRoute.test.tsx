import { fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router';
import { describe, expect, it, vi } from 'vitest';
import { ApiError } from '../api/errors';
import { createMockAuthContext } from '../test/testUtils';
import { AuthContext, type AuthContextValue } from './authContextValue';
import { ProtectedRoute } from './ProtectedRoute';
import { PublicOnlyRoute } from './PublicOnlyRoute';

function LoginProbe() {
  const location = useLocation();
  const state = location.state as { from?: string } | null;
  return <div>Login target from={state?.from ?? 'none'}</div>;
}

function renderWithRoutes(authOverrides: Partial<AuthContextValue>, initialEntry: string) {
  return render(
    <MemoryRouter initialEntries={[initialEntry]}>
      <AuthContext.Provider value={createMockAuthContext(authOverrides)}>
        <Routes>
          <Route element={<PublicOnlyRoute />}>
            <Route path="/login" element={<LoginProbe />} />
          </Route>
          <Route element={<ProtectedRoute />}>
            <Route path="/" element={<div>DashboardPage</div>} />
            <Route path="/documents" element={<div>DocumentsPage</div>} />
          </Route>
        </Routes>
      </AuthContext.Provider>
    </MemoryRouter>,
  );
}

describe('ProtectedRoute and PublicOnlyRoute', () => {
  it('shows spinner while session bootstrap is loading', () => {
    renderWithRoutes({ status: 'loading' }, '/documents');
    expect(screen.getByRole('status')).toBeInTheDocument();
    expect(screen.queryByText('DocumentsPage')).not.toBeInTheDocument();
  });

  it('shows retryable connection screen on bootstrap network error without rendering protected content', () => {
    const retryBootstrap = vi.fn();
    renderWithRoutes(
      {
        status: 'loading',
        bootstrapError: new ApiError({
          status: null,
          errorCode: 'NETWORK_ERROR',
          title: 'Network Error',
          detail: 'Offline',
          isNetworkError: true,
        }),
        retryBootstrap,
      },
      '/documents',
    );

    expect(screen.getByRole('heading', { name: 'Unable to verify your session' })).toBeInTheDocument();
    expect(screen.queryByText('DocumentsPage')).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Retry connection' }));
    expect(retryBootstrap).toHaveBeenCalledTimes(1);
  });

  it('redirects unauthenticated users to /login with safe return path', () => {
    renderWithRoutes({ status: 'unauthenticated' }, '/documents?status=FAILED');
    expect(screen.getByText('Login target from=/documents?status=FAILED')).toBeInTheDocument();
  });

  it('renders protected content for authenticated users and redirects them off /login', () => {
    renderWithRoutes(
      {
        status: 'authenticated',
        user: { id: 'u1', fullName: 'Jane', email: 'jane@example.com', role: 'USER' },
      },
      '/documents',
    );
    expect(screen.getByText('DocumentsPage')).toBeInTheDocument();

    renderWithRoutes(
      {
        status: 'authenticated',
        user: { id: 'u1', fullName: 'Jane', email: 'jane@example.com', role: 'USER' },
      },
      '/login',
    );
    expect(screen.getByText('DashboardPage')).toBeInTheDocument();
  });
});
