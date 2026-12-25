import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { useNavigate } from 'react-router';
import * as authApi from '../api/authApi';
import { configureApiAuth, resetApiAuth, resetUnauthorizedGuard } from '../api/client';
import {
  getUserFriendlyErrorMessage,
  isUnauthorizedSessionError,
  parseApiError,
  type ApiError,
} from '../api/errors';
import * as userApi from '../api/userApi';
import type {
  ChangePasswordRequest,
  LoginRequest,
  LoginResponse,
  RegisterRequest,
  UserProfile,
} from '../types';
import {
  AuthContext,
  type AuthContextValue,
  type AuthStatus,
  type AuthUser,
  type SessionNotice,
} from './authContextValue';
import { clearSession, getToken, setSession } from './tokenStore';

export interface AuthProviderProps {
  readonly children: ReactNode;
}

export function AuthProvider({ children }: AuthProviderProps) {
  const navigate = useNavigate();

  const [initialHasToken] = useState<boolean>(() => getToken() !== null);
  const [status, setStatus] = useState<AuthStatus>(() =>
    initialHasToken ? 'loading' : 'unauthenticated',
  );
  const [user, setUser] = useState<AuthUser | null>(null);
  const [bootstrapError, setBootstrapError] = useState<ApiError | null>(null);
  const [sessionNotice, setSessionNotice] = useState<SessionNotice | null>(null);
  const [shouldBootstrap, setShouldBootstrap] = useState<boolean>(initialHasToken);
  const [bootstrapAttempt, setBootstrapAttempt] = useState(0);

  const bootstrappingRef = useRef<boolean>(initialHasToken);

  const clearSessionNotice = useCallback(() => {
    setSessionNotice(null);
  }, []);

  const handleUnauthorized = useCallback((error: ApiError) => {
    // Bootstrap handles its own 401 cleanly without displaying a mid-session expiry banner.
    if (bootstrappingRef.current) {
      return;
    }
    clearSession();
    setUser(null);
    setBootstrapError(null);
    setShouldBootstrap(false);
    setStatus('unauthenticated');
    setSessionNotice({
      variant: 'warning',
      message: getUserFriendlyErrorMessage(error),
    });
  }, []);

  useEffect(() => {
    configureApiAuth({
      getToken: () => getToken(),
      onUnauthorized: handleUnauthorized,
    });
    return () => {
      resetApiAuth();
    };
  }, [handleUnauthorized]);

  useEffect(() => {
    if (!shouldBootstrap) {
      bootstrappingRef.current = false;
      return;
    }

    let active = true;
    const controller = new AbortController();
    bootstrappingRef.current = true;

    void userApi
      .getMe(controller.signal)
      .then((profile) => {
        if (!active) {
          return;
        }
        bootstrappingRef.current = false;
        resetUnauthorizedGuard();
        setUser(profile);
        setBootstrapError(null);
        setShouldBootstrap(false);
        setStatus('authenticated');
      })
      .catch((rawError: unknown) => {
        if (!active) {
          return;
        }
        const apiError = parseApiError(rawError);
        if (apiError.isCanceled) {
          return;
        }
        bootstrappingRef.current = false;
        setShouldBootstrap(false);

        if (isUnauthorizedSessionError(apiError)) {
          clearSession();
          resetUnauthorizedGuard();
          setUser(null);
          setBootstrapError(null);
          setStatus('unauthenticated');
          return;
        }

        // Preserve the token on network/timeout/5xx errors so the user can retry cleanly.
        setBootstrapError(apiError);
        setStatus('loading');
      });

    return () => {
      active = false;
      controller.abort();
    };
  }, [shouldBootstrap, bootstrapAttempt]);

  const retryBootstrap = useCallback(() => {
    if (getToken() === null) {
      bootstrappingRef.current = false;
      setBootstrapError(null);
      setShouldBootstrap(false);
      setStatus('unauthenticated');
      return;
    }
    bootstrappingRef.current = true;
    setBootstrapError(null);
    setStatus('loading');
    setShouldBootstrap(true);
    setBootstrapAttempt((current) => current + 1);
  }, []);

  const login = useCallback(async (request: LoginRequest): Promise<LoginResponse> => {
    const response = await authApi.login(request);
    setSession(response.accessToken, response.expiresIn);
    resetUnauthorizedGuard();
    bootstrappingRef.current = false;
    setUser(response.user);
    setBootstrapError(null);
    setSessionNotice(null);
    setShouldBootstrap(false);
    setStatus('authenticated');
    return response;
  }, []);

  const register = useCallback(async (request: RegisterRequest): Promise<UserProfile> => {
    return authApi.register(request);
  }, []);

  const logout = useCallback(async (): Promise<void> => {
    try {
      await authApi.logout();
    } catch {
      // Clear local session regardless of backend logout outcome (e.g. expired token or offline).
    } finally {
      clearSession();
      resetUnauthorizedGuard();
      bootstrappingRef.current = false;
      setUser(null);
      setBootstrapError(null);
      setShouldBootstrap(false);
      setStatus('unauthenticated');
      setSessionNotice({
        variant: 'info',
        message: 'You have been signed out.',
      });
      navigate('/login', { replace: true });
    }
  }, [navigate]);

  const refreshUser = useCallback(async (signal?: AbortSignal): Promise<UserProfile> => {
    const profile = await userApi.getMe(signal);
    setUser(profile);
    return profile;
  }, []);

  const changePassword = useCallback(
    async (request: ChangePasswordRequest): Promise<void> => {
      await userApi.changePassword(request);
      // Backend atomically increments token_version, revoking the current JWT immediately.
      clearSession();
      resetUnauthorizedGuard();
      bootstrappingRef.current = false;
      setUser(null);
      setBootstrapError(null);
      setShouldBootstrap(false);
      setStatus('unauthenticated');
      setSessionNotice({
        variant: 'success',
        message: 'Password changed successfully. Please sign in with your new password.',
      });
      navigate('/login', { replace: true });
    },
    [navigate],
  );

  const value = useMemo<AuthContextValue>(
    () => ({
      status,
      user,
      bootstrapError,
      sessionNotice,
      clearSessionNotice,
      retryBootstrap,
      login,
      register,
      logout,
      refreshUser,
      changePassword,
    }),
    [
      status,
      user,
      bootstrapError,
      sessionNotice,
      clearSessionNotice,
      retryBootstrap,
      login,
      register,
      logout,
      refreshUser,
      changePassword,
    ],
  );

  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}
