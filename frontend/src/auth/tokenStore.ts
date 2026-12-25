const TOKEN_STORAGE_KEY = 'documind.auth.token';
const EXPIRES_AT_STORAGE_KEY = 'documind.auth.expiresAt';

let memoryToken: string | null = null;
let memoryExpiresAt: number | null = null;
let hydrated = false;

function getSessionStorage(): Storage | null {
  try {
    if (typeof window === 'undefined' || !window.sessionStorage) {
      return null;
    }
    return window.sessionStorage;
  } catch {
    return null;
  }
}

function safeRemove(storage: Storage | null, key: string): void {
  if (!storage) {
    return;
  }
  try {
    storage.removeItem(key);
  } catch {
    // Restricted privacy mode; memory state is already cleared.
  }
}

function parseStoredExpiry(rawExpiry: string | null): number | null {
  if (!rawExpiry || !/^\d+$/.test(rawExpiry)) {
    return null;
  }
  const parsed = Number(rawExpiry);
  if (!Number.isSafeInteger(parsed) || parsed <= 0) {
    return null;
  }
  return parsed;
}

function clearMemory(): void {
  memoryToken = null;
  memoryExpiresAt = null;
  hydrated = true;
}

function hydrateIfNeeded(): void {
  if (hydrated) {
    return;
  }
  hydrated = true;
  const storage = getSessionStorage();
  if (!storage) {
    return;
  }

  let storedToken: string | null;
  let storedExpiryRaw: string | null;
  try {
    storedToken = storage.getItem(TOKEN_STORAGE_KEY);
    storedExpiryRaw = storage.getItem(EXPIRES_AT_STORAGE_KEY);
  } catch {
    return;
  }

  if (!storedToken && !storedExpiryRaw) {
    return;
  }

  const parsedExpiry = parseStoredExpiry(storedExpiryRaw);
  if (!storedToken || storedToken.trim().length === 0 || parsedExpiry === null) {
    clearSession();
    return;
  }

  memoryToken = storedToken;
  memoryExpiresAt = parsedExpiry;
}

/**
 * Stores the active JWT in module-scoped memory mirrored to `sessionStorage` so reloads within
 * the same browser tab preserve the session and closing the tab discards it.
 *
 * Security note: `sessionStorage` is JavaScript-readable and is NOT immune to XSS. Defence in depth
 * relies on the strict Nginx CSP (`script-src 'self'`), ESLint's `dangerouslySetInnerHTML` ban,
 * safe Markdown rendering, and short 60-minute JWT expiry. Never use `localStorage`, never store
 * passwords, never log tokens, and never place JWTs in URLs or route state.
 */
export function setSession(
  accessToken: string,
  expiresInSeconds: number,
  nowMs: number = Date.now(),
): number {
  if (!accessToken || accessToken.trim().length === 0) {
    throw new Error('Access token must not be empty.');
  }
  if (!Number.isFinite(expiresInSeconds) || expiresInSeconds <= 0) {
    throw new Error('Token expiry duration must be a positive number of seconds.');
  }

  const expiresAt = Math.floor(nowMs + expiresInSeconds * 1000);
  memoryToken = accessToken;
  memoryExpiresAt = expiresAt;
  hydrated = true;

  const storage = getSessionStorage();
  if (storage) {
    try {
      storage.setItem(TOKEN_STORAGE_KEY, accessToken);
      storage.setItem(EXPIRES_AT_STORAGE_KEY, String(expiresAt));
    } catch {
      // Gracefully fall back to memory-only storage in restricted environments.
    }
  }

  return expiresAt;
}

export function clearSession(): void {
  clearMemory();
  const storage = getSessionStorage();
  safeRemove(storage, TOKEN_STORAGE_KEY);
  safeRemove(storage, EXPIRES_AT_STORAGE_KEY);
}

export function getExpiresAt(nowMs: number = Date.now()): number | null {
  hydrateIfNeeded();
  if (!memoryToken || memoryExpiresAt === null) {
    return null;
  }
  if (nowMs >= memoryExpiresAt) {
    clearSession();
    return null;
  }
  return memoryExpiresAt;
}

export function getToken(nowMs: number = Date.now()): string | null {
  hydrateIfNeeded();
  if (!memoryToken || memoryExpiresAt === null) {
    return null;
  }
  if (nowMs >= memoryExpiresAt) {
    clearSession();
    return null;
  }
  return memoryToken;
}

export function isExpired(nowMs: number = Date.now()): boolean {
  return getToken(nowMs) === null;
}

/** Test helper: drops the in-memory cache without clearing sessionStorage to simulate a reload. */
export function resetTokenStoreCache(): void {
  memoryToken = null;
  memoryExpiresAt = null;
  hydrated = false;
}
