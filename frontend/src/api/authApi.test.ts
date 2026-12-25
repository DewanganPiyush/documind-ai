import { beforeEach, describe, expect, it, vi } from 'vitest';
import * as authApi from './authApi';
import { apiClient } from './client';

describe('authApi', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  it('posts register payload with skipAuth and forwards AbortSignal', async () => {
    const controller = new AbortController();
    const expectedUser = {
      id: 'u-1',
      email: 'alice@example.com',
      fullName: 'Alice Example',
      role: 'USER' as const,
      createdAt: '2026-12-26T00:00:00Z',
    };
    const postSpy = vi.spyOn(apiClient, 'post').mockResolvedValue({ data: expectedUser });

    const payload = {
      fullName: 'Alice Example',
      email: 'alice@example.com',
      password: 'Str0ngPassword!',
    };
    const result = await authApi.register(payload, controller.signal);

    expect(postSpy).toHaveBeenCalledWith('/auth/register', payload, {
      skipAuth: true,
      signal: controller.signal,
    });
    expect(result).toEqual(expectedUser);
  });

  it('posts login payload with skipAuth and forwards AbortSignal', async () => {
    const controller = new AbortController();
    const expectedLogin = {
      accessToken: 'test-token-value',
      tokenType: 'Bearer' as const,
      expiresAt: '2026-12-26T01:00:00Z',
      expiresInSeconds: 3600,
      user: {
        id: 'u-1',
        email: 'alice@example.com',
        fullName: 'Alice Example',
        role: 'USER' as const,
        createdAt: '2026-12-26T00:00:00Z',
      },
    };
    const postSpy = vi.spyOn(apiClient, 'post').mockResolvedValue({ data: expectedLogin });

    const payload = { email: 'alice@example.com', password: 'Str0ngPassword!' };
    const result = await authApi.login(payload, controller.signal);

    expect(postSpy).toHaveBeenCalledWith('/auth/login', payload, {
      skipAuth: true,
      signal: controller.signal,
    });
    expect(result).toEqual(expectedLogin);
  });

  it('posts logout without skipAuth so Bearer auth applies', async () => {
    const postSpy = vi.spyOn(apiClient, 'post').mockResolvedValue({ data: undefined });

    await expect(authApi.logout()).resolves.toBeUndefined();
    expect(postSpy).toHaveBeenCalledWith('/auth/logout');
    expect(postSpy.mock.calls[0]?.[2]).toBeUndefined();
  });
});
