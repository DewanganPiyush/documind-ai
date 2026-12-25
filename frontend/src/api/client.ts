import axios, { type AxiosInstance, type AxiosRequestConfig } from 'axios';
import { isUnauthorizedSessionError, parseApiError, type ApiError } from './errors';

export const DEFAULT_API_BASE_URL = '/api/v1';

export const API_TIMEOUTS = {
  /** Standard JSON endpoints (auth, profile, dashboard, documents list/detail/status, history). */
  default: 30_000,
  /** Multipart PDF uploads up to 20 MB. */
  upload: 120_000,
  /** Synchronous RAG chat completion (above backend worst-case ~128s, below Nginx 180s). */
  chat: 150_000,
} as const;

export interface ApiRequestConfig<D = unknown> extends AxiosRequestConfig<D> {
  /** When true, skips attaching Authorization and bypasses global 401 session handling. */
  skipAuth?: boolean;
}

export interface ApiAuthHooks {
  readonly getToken: () => string | null;
  readonly onUnauthorized: (error: ApiError) => void;
}

const PUBLIC_AUTH_PATHS = new Set(['/auth/login', '/auth/register']);

let authHooks: ApiAuthHooks = {
  getToken: () => null,
  onUnauthorized: () => {},
};
let unauthorizedDispatchInFlight = false;

/**
 * Resolves the API base URL. Defaults to same-origin `/api/v1` so both Vite dev proxy
 * and Docker Nginx proxy work with the strict CSP (`connect-src 'self'`) and no CORS changes.
 */
export function resolveApiBaseUrl(configured?: string): string {
  const trimmed = configured?.trim() ?? '';
  if (trimmed.length === 0) {
    return DEFAULT_API_BASE_URL;
  }
  return trimmed.replace(/\/+$/, '');
}

/** Registers token lookup and single-fire unauthorized session callbacks (wired by AuthContext in CP2). */
export function configureApiAuth(hooks: ApiAuthHooks): void {
  authHooks = hooks;
}

/** Resets auth hooks to safe no-ops (used in tests and teardown). */
export function resetApiAuth(): void {
  authHooks = {
    getToken: () => null,
    onUnauthorized: () => {},
  };
  unauthorizedDispatchInFlight = false;
}

/** Clears the single-fire 401 guard after the user logs back in or finishes signing out. */
export function resetUnauthorizedGuard(): void {
  unauthorizedDispatchInFlight = false;
}

function isPublicAuthRequest(url?: string): boolean {
  if (!url) {
    return false;
  }
  const pathOnly = url.split('?')[0].split('#')[0];
  for (const publicPath of PUBLIC_AUTH_PATHS) {
    if (pathOnly === publicPath || pathOnly.endsWith(publicPath)) {
      return true;
    }
  }
  return false;
}

/**
 * Creates a configured Axios instance with Bearer token injection, FormData header safety,
 * RFC 9457 ProblemDetail normalization, and deduplicated global 401 handling.
 */
export function createApiClient(baseURL: string = DEFAULT_API_BASE_URL): AxiosInstance {
  const instance = axios.create({
    baseURL,
    timeout: API_TIMEOUTS.default,
    headers: {
      Accept: 'application/json, application/problem+json',
    },
  });

  instance.interceptors.request.use((config) => {
    const requestConfig = config as typeof config & ApiRequestConfig;

    // Setting Content-Type to false prevents Axios from falling back to x-www-form-urlencoded
    // or serializing FormData as JSON, letting the browser emit the multipart boundary header.
    if (typeof FormData !== 'undefined' && requestConfig.data instanceof FormData) {
      requestConfig.headers.set('Content-Type', false);
    }

    if (!requestConfig.skipAuth && !isPublicAuthRequest(requestConfig.url)) {
      const token = authHooks.getToken();
      if (token && token.trim().length > 0) {
        requestConfig.headers.set('Authorization', `Bearer ${token}`);
      }
    }

    return requestConfig;
  });

  instance.interceptors.response.use(
    (response) => response,
    (error: unknown) => {
      const apiError = parseApiError(error);
      const rawConfig = axios.isAxiosError(error)
        ? (error.config as ApiRequestConfig | undefined)
        : undefined;

      const skipUnauthorizedHandler =
        apiError.isCanceled ||
        rawConfig?.skipAuth === true ||
        isPublicAuthRequest(rawConfig?.url);

      if (!skipUnauthorizedHandler && isUnauthorizedSessionError(apiError)) {
        if (!unauthorizedDispatchInFlight) {
          unauthorizedDispatchInFlight = true;
          try {
            authHooks.onUnauthorized(apiError);
          } finally {
            // Reset asynchronously on the next microtask so concurrent in-flight 401s in the same
            // burst are deduplicated while future sessions can trigger normally if needed.
            queueMicrotask(() => {
              unauthorizedDispatchInFlight = false;
            });
          }
        }
      }

      return Promise.reject(apiError);
    },
  );

  return instance;
}

export const apiClient: AxiosInstance = createApiClient(
  resolveApiBaseUrl(import.meta.env.VITE_API_BASE_URL),
);
