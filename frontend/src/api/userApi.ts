import type { ChangePasswordRequest, UserProfile } from '../types';
import { apiClient } from './client';

export async function getMe(signal?: AbortSignal): Promise<UserProfile> {
  const response = await apiClient.get<UserProfile>('/users/me', { signal });
  return response.data;
}

export async function changePassword(request: ChangePasswordRequest): Promise<void> {
  await apiClient.put<void>('/users/me/password', request);
}
