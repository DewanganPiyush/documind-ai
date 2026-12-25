import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  clearSession,
  getExpiresAt,
  getToken,
  isExpired,
  resetTokenStoreCache,
  setSession,
} from './tokenStore';

describe('tokenStore', () => {
  afterEach(() => {
    vi.restoreAllMocks();
    clearSession();
    try {
      window.sessionStorage.clear();
    } catch {
      // Ignore if mocked getter threw.
    }
    resetTokenStoreCache();
  });

  it('stores and returns token with computed expiry and mirrors to sessionStorage', () => {
    const now = 1_700_000_000_000;
    const expiresAt = setSession('jwt-abc', 3600, now);

    expect(expiresAt).toBe(now + 3_600_000);
    expect(getToken(now + 1000)).toBe('jwt-abc');
    expect(getExpiresAt(now + 1000)).toBe(expiresAt);
    expect(isExpired(now + 1000)).toBe(false);
    expect(window.sessionStorage.getItem('documind.auth.token')).toBe('jwt-abc');
    expect(window.sessionStorage.getItem('documind.auth.expiresAt')).toBe(String(expiresAt));

    // Simulate reload: drop memory cache and hydrate from sessionStorage.
    resetTokenStoreCache();
    expect(getToken(now + 2000)).toBe('jwt-abc');
  });

  it('returns null and clears stale data when expired, missing, or malformed', () => {
    const now = 1_700_000_000_000;
    setSession('jwt-short', 60, now);
    expect(getToken(now + 60_000)).toBeNull();
    expect(isExpired(now + 60_000)).toBe(true);
    expect(window.sessionStorage.getItem('documind.auth.token')).toBeNull();

    // Missing token
    resetTokenStoreCache();
    expect(getToken(now)).toBeNull();
    expect(getExpiresAt(now)).toBeNull();

    // Malformed expiry
    window.sessionStorage.setItem('documind.auth.token', 'jwt-malformed');
    window.sessionStorage.setItem('documind.auth.expiresAt', 'not-a-number');
    resetTokenStoreCache();
    expect(getToken(now)).toBeNull();
    expect(window.sessionStorage.getItem('documind.auth.token')).toBeNull();
    expect(window.sessionStorage.getItem('documind.auth.expiresAt')).toBeNull();
  });

  it('rejects empty tokens and non-positive expiry values', () => {
    expect(() => setSession('', 3600)).toThrow();
    expect(() => setSession('jwt-valid', 0)).toThrow();
    expect(() => setSession('jwt-valid', -10)).toThrow();
  });

  it('falls back to memory-only storage when sessionStorage is unavailable or throws', () => {
    const originalDescriptor = Object.getOwnPropertyDescriptor(window, 'sessionStorage');

    Object.defineProperty(window, 'sessionStorage', {
      configurable: true,
      get() {
        throw new Error('SecurityError: storage disabled');
      },
    });
    try {
      resetTokenStoreCache();
      setSession('jwt-memory-only', 300, 1000);
      expect(getToken(2000)).toBe('jwt-memory-only');
      clearSession();
      expect(getToken(2000)).toBeNull();
    } finally {
      if (originalDescriptor) {
        Object.defineProperty(window, 'sessionStorage', originalDescriptor);
      }
    }

    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new Error('QuotaExceededError');
    });
    vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => {
      throw new Error('SecurityError');
    });
    vi.spyOn(Storage.prototype, 'removeItem').mockImplementation(() => {
      throw new Error('SecurityError');
    });

    resetTokenStoreCache();
    setSession('jwt-fallback', 300, 1000);
    expect(getToken(2000)).toBe('jwt-fallback');
    clearSession();
    expect(getToken(2000)).toBeNull();
  });
});
