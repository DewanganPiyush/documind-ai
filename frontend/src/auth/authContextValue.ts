import { createContext } from 'react';
import type { ApiError } from '../api/errors';
import type {
  ChangePasswordRequest,
  LoginRequest,
  LoginResponse,
  RegisterRequest,
  UserProfile,
  UserSummary,
} from '../types';

export type AuthStatus = 'loading' | 'authenticated' | 'unauthenticated';

export type AuthUser = UserSummary & { readonly createdAt?: string };

export interface SessionNotice {
  readonly variant: 'info' | 'success' | 'warning';
  readonly message: string;
}

export interface AuthContextValue {
  readonly status: AuthStatus;
  readonly user: AuthUser | null;
  readonly bootstrapError: ApiError | null;
  readonly sessionNotice: SessionNotice | null;
  readonly clearSessionNotice: () => void;
  readonly retryBootstrap: () => void;
  readonly login: (request: LoginRequest) => Promise<LoginResponse>;
  readonly register: (request: RegisterRequest) => Promise<UserProfile>;
  readonly logout: () => Promise<void>;
  readonly refreshUser: (signal?: AbortSignal) => Promise<UserProfile>;
  readonly changePassword: (request: ChangePasswordRequest) => Promise<void>;
}

export const AuthContext = createContext<AuthContextValue | null>(null);
