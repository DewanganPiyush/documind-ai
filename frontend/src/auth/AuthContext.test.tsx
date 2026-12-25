import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { StrictMode } from 'react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authApi from '../api/authApi';
import { resetApiAuth } from '../api/client';
import { ApiError } from '../api/errors';
import * as userApi from '../api/userApi';
import { useAuth } from '../hooks/useAuth';
import { AuthProvider } from './AuthContext';
import { clearSession, getToken, resetTokenStoreCache, setSession } from './tokenStore';

vi.mock('../api/authApi');
vi.mock('../api/userApi');

const SAMPLE_PROFILE = {
  id: 'u1',
  fullName: 'Jane Doe',
  email: 'jane@example.com',
  role: 'USER' as const,
  createdAt: '2026-12-01T10:00:00Z',
};

function Harness() {
  const auth = useAuth();
  return (
    <div>
      <span data-testid="status">{auth.status}</span>
      <span data-testid="user">{auth.user?.email ?? 'none'}</span>
      <span data-testid="error">{auth.bootstrapError?.errorCode ?? 'none'}</span>
      <span data-testid="notice">{auth.sessionNotice?.message ?? 'none'}</span>
      <button type="button" onClick={auth.retryBootstrap}>
        Retry
      </button>
      <button
        type="button"
        onClick={() => void auth.login({ email: 'jane@example.com', password: 'Password1' })}
      >
        DoLogin
      </button>
      <button
        type="button"
        onClick={() =>
          void auth.register({
            fullName: 'Jane Doe',
            email: 'jane@example.com',
            password: 'Password1',
          })
        }
      >
        DoRegister
      </button>
      <button type="button" onClick={() => void auth.logout()}>
        DoLogout
      </button>
      <button
        type="button"
        onClick={() =>
          void auth.changePassword({
            currentPassword: 'Password1',
            newPassword: 'Password2',
          })
        }
      >
        DoChangePassword
      </button>
    </div>
  );
}

function renderHarness(strict = false) {
  const tree = (
    <MemoryRouter initialEntries={['/']}>
      <AuthProvider>
        <Routes>
          <Route path="/" element={<Harness />} />
          <Route
            path="/login"
            element={
              <div>
                <span>LoginScreen</span>
                <Harness />
              </div>
            }
          />
        </Routes>
      </AuthProvider>
    </MemoryRouter>
  );
  return render(strict ? <StrictMode>{tree}</StrictMode> : tree);
}

describe('AuthContext', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    clearSession();
    window.sessionStorage.clear();
    resetTokenStoreCache();
    resetApiAuth();
  });

  afterEach(() => {
    clearSession();
    resetTokenStoreCache();
    resetApiAuth();
  });

  it('initializes unauthenticated immediately when no token or expired token is stored', () => {
    renderHarness();
    expect(screen.getByTestId('status')).toHaveTextContent('unauthenticated');
    expect(userApi.getMe).not.toHaveBeenCalled();
  });

  it('clears expired token on mount without calling /users/me', () => {
    setSession('expired', 1, Date.now() - 10_000);
    resetTokenStoreCache();

    renderHarness();
    expect(screen.getByTestId('status')).toHaveTextContent('unauthenticated');
    expect(getToken()).toBeNull();
    expect(userApi.getMe).not.toHaveBeenCalled();
  });

  it('bootstraps session cleanly including under React StrictMode', async () => {
    setSession('valid-jwt', 3600);
    vi.mocked(userApi.getMe).mockResolvedValue(SAMPLE_PROFILE);

    renderHarness(true);
    await waitFor(() => {
      expect(screen.getByTestId('status')).toHaveTextContent('authenticated');
    });
    expect(screen.getByTestId('user')).toHaveTextContent('jane@example.com');
  });

  it.each(['TOKEN_INVALID', 'TOKEN_REVOKED'] as const)(
    'clears session and marks unauthenticated when bootstrap returns %s',
    async (errorCode) => {
      setSession('stale-jwt', 3600);
      vi.mocked(userApi.getMe).mockRejectedValue(
        new ApiError({
          status: 401,
          errorCode,
          title: 'Unauthorized',
          detail: 'Invalid or revoked',
        }),
      );

      renderHarness();
      await waitFor(() => {
        expect(screen.getByTestId('status')).toHaveTextContent('unauthenticated');
      });
      expect(getToken()).toBeNull();
    },
  );

  it('preserves token on bootstrap network error and succeeds on retryBootstrap', async () => {
    setSession('valid-jwt', 3600);
    vi.mocked(userApi.getMe)
      .mockRejectedValueOnce(
        new ApiError({
          status: null,
          errorCode: 'NETWORK_ERROR',
          title: 'Network Error',
          detail: 'Offline',
          isNetworkError: true,
        }),
      )
      .mockResolvedValueOnce(SAMPLE_PROFILE);

    renderHarness();
    await waitFor(() => {
      expect(screen.getByTestId('error')).toHaveTextContent('NETWORK_ERROR');
    });
    expect(screen.getByTestId('status')).toHaveTextContent('loading');
    expect(getToken()).toBe('valid-jwt');

    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    await waitFor(() => {
      expect(screen.getByTestId('status')).toHaveTextContent('authenticated');
    });
    expect(screen.getByTestId('error')).toHaveTextContent('none');
  });

  it('handles login, register without auto-login, logout (even on API error), and password change logout', async () => {
    vi.mocked(authApi.register).mockResolvedValue(SAMPLE_PROFILE);
    vi.mocked(authApi.login).mockResolvedValue({
      accessToken: 'new-jwt',
      tokenType: 'Bearer',
      expiresIn: 3600,
      user: {
        id: 'u1',
        fullName: 'Jane Doe',
        email: 'jane@example.com',
        role: 'USER',
      },
    });
    vi.mocked(authApi.logout).mockRejectedValue(new Error('network down'));
    vi.mocked(userApi.changePassword).mockResolvedValue(undefined);

    renderHarness();
    fireEvent.click(screen.getByRole('button', { name: 'DoRegister' }));
    await waitFor(() => expect(authApi.register).toHaveBeenCalledTimes(1));
    expect(screen.getByTestId('status')).toHaveTextContent('unauthenticated');
    expect(getToken()).toBeNull();

    fireEvent.click(screen.getByRole('button', { name: 'DoLogin' }));
    await waitFor(() => expect(screen.getByTestId('status')).toHaveTextContent('authenticated'));
    expect(getToken()).toBe('new-jwt');

    fireEvent.click(screen.getByRole('button', { name: 'DoLogout' }));
    await waitFor(() => expect(screen.getByText('LoginScreen')).toBeInTheDocument());
    expect(getToken()).toBeNull();
    expect(screen.getByTestId('notice')).toHaveTextContent('You have been signed out.');

    fireEvent.click(screen.getByRole('button', { name: 'DoLogin' }));
    await waitFor(() => expect(screen.getByTestId('status')).toHaveTextContent('authenticated'));

    fireEvent.click(screen.getByRole('button', { name: 'DoChangePassword' }));
    await waitFor(() => expect(screen.getByTestId('status')).toHaveTextContent('unauthenticated'));
    expect(getToken()).toBeNull();
    expect(screen.getByTestId('notice')).toHaveTextContent(
      'Password changed successfully. Please sign in with your new password.',
    );
  });
});
