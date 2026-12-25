import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { describe, expect, it, vi } from 'vitest';
import { ApiError } from '../api/errors';
import { AuthContext } from '../auth/authContextValue';
import type { LoginResponse } from '../types';
import { createMockAuthContext } from '../test/testUtils';
import { LoginPage } from './LoginPage';

function renderLogin(
  authOverrides: Parameters<typeof createMockAuthContext>[0],
  initialEntry: string | { pathname: string; state?: unknown } = '/login',
) {
  const auth = createMockAuthContext(authOverrides);
  render(
    <MemoryRouter initialEntries={[initialEntry]}>
      <AuthContext.Provider value={auth}>
        <Routes>
          <Route path="/login" element={<LoginPage />} />
          <Route path="/" element={<div>DashboardHome</div>} />
          <Route path="/documents" element={<div>DocumentsTarget</div>} />
        </Routes>
      </AuthContext.Provider>
    </MemoryRouter>,
  );
  return auth;
}

describe('LoginPage', () => {
  it('prefills email and banner from registration state and redirects to safe return path on login', async () => {
    const login = vi.fn().mockResolvedValue({
      accessToken: 'jwt',
      tokenType: 'Bearer',
      expiresIn: 3600,
      user: { id: 'u1', fullName: 'Jane', email: 'jane@example.com', role: 'USER' },
    });

    renderLogin(
      { login },
      {
        pathname: '/login',
        state: {
          prefillEmail: 'jane@example.com',
          notice: 'Account created. Please sign in.',
          noticeVariant: 'success',
          from: '/documents',
        },
      },
    );

    expect(screen.getByText('Account created. Please sign in.')).toBeInTheDocument();
    expect(screen.getByLabelText('Email address')).toHaveValue('jane@example.com');

    fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'Secret123' } });
    fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));

    await waitFor(() => expect(screen.getByText('DocumentsTarget')).toBeInTheDocument());
    expect(login).toHaveBeenCalledWith({ email: 'jane@example.com', password: 'Secret123' });
  });

  it('rejects unsafe external return path and defaults to /', async () => {
    const login = vi.fn().mockResolvedValue({
      accessToken: 'jwt',
      tokenType: 'Bearer',
      expiresIn: 3600,
      user: { id: 'u1', fullName: 'Jane', email: 'jane@example.com', role: 'USER' },
    });

    renderLogin(
      { login },
      { pathname: '/login', state: { from: '//evil.example/phish' } },
    );

    fireEvent.change(screen.getByLabelText('Email address'), {
      target: { value: 'jane@example.com' },
    });
    fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'Secret123' } });
    fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));

    await waitFor(() => expect(screen.getByText('DashboardHome')).toBeInTheDocument());
  });

  it('shows inline error on 401 INVALID_CREDENTIALS and maps server fieldErrors', async () => {
    const logout = vi.fn();
    const login = vi
      .fn()
      .mockRejectedValueOnce(
        new ApiError({
          status: 401,
          errorCode: 'INVALID_CREDENTIALS',
          title: 'Unauthorized',
          detail: 'Invalid email or password',
        }),
      )
      .mockRejectedValueOnce(
        new ApiError({
          status: 400,
          errorCode: 'VALIDATION_FAILED',
          title: 'Bad Request',
          detail: 'Validation failed',
          fieldErrors: [{ field: 'email', message: 'must be a valid email' }],
        }),
      );

    renderLogin({ login, logout });

    fireEvent.change(screen.getByLabelText('Email address'), {
      target: { value: 'jane@example.com' },
    });
    fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'wrong' } });
    fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));

    expect(await screen.findByText('Invalid email or password.')).toBeInTheDocument();
    expect(logout).not.toHaveBeenCalled();

    fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));
    expect(await screen.findByText('must be a valid email')).toBeInTheDocument();
  });

  it('disables submit button while login request is in flight', async () => {
    let resolveLogin: (() => void) | undefined;
    const login = vi.fn(
      () =>
        new Promise<LoginResponse>((resolve) => {
          resolveLogin = () =>
            resolve({
              accessToken: 'jwt',
              tokenType: 'Bearer',
              expiresIn: 3600,
              user: { id: 'u1', fullName: 'Jane', email: 'jane@example.com', role: 'USER' },
            });
        }),
    );

    renderLogin({ login });

    fireEvent.change(screen.getByLabelText('Email address'), {
      target: { value: 'jane@example.com' },
    });
    fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'Secret123' } });
    fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));

    expect(screen.getByRole('button', { name: 'Sign in' })).toBeDisabled();
    resolveLogin?.();
    await waitFor(() => expect(screen.getByText('DashboardHome')).toBeInTheDocument());
  });
});
