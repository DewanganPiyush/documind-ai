import { beforeEach, describe, expect, it, vi } from 'vitest';
import { apiClient } from './client';
import * as userApi from './userApi';

describe('userApi', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  it('fetches current user profile and forwards AbortSignal', async () => {
    const controller = new AbortController();
    const expectedUser = {
      id: 'u-1',
      email: 'alice@example.com',
      fullName: 'Alice Example',
      role: 'USER' as const,
      createdAt: '2026-12-26T00:00:00Z',
    };
    const getSpy = vi.spyOn(apiClient, 'get').mockResolvedValue({ data: expectedUser });

    const result = await userApi.getMe(controller.signal);

    expect(getSpy).toHaveBeenCalledWith('/users/me', { signal: controller.signal });
    expect(result).toEqual(expectedUser);
  });

  it('sends password change payload via PUT /users/me/password', async () => {
    const putSpy = vi.spyOn(apiClient, 'put').mockResolvedValue({ data: undefined });
    const payload = {
      currentPassword: 'OldPassword1!',
      newPassword: 'NewPassword2!',
    };

    await expect(userApi.changePassword(payload)).resolves.toBeUndefined();
    expect(putSpy).toHaveBeenCalledWith('/users/me/password', payload);
  });
});
