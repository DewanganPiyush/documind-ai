import type { LoginRequest, LoginResponse, RegisterRequest, UserProfile } from '../types';
import { apiClient, type ApiRequestConfig } from './client';

export async function register(
  request: RegisterRequest,
  signal?: AbortSignal,
): Promise<UserProfile> {
  const response = await apiClient.post<UserProfile>('/auth/register', request, {
    skipAuth: true,
    signal,
  } as ApiRequestConfig<RegisterRequest>);
  return response.data;
}

export async function login(
  request: LoginRequest,
  signal?: AbortSignal,
): Promise<LoginResponse> {
  const response = await apiClient.post<LoginResponse>('/auth/login', request, {
    skipAuth: true,
    signal,
  } as ApiRequestConfig<LoginRequest>);
  return response.data;
}

export async function logout(): Promise<void> {
  await apiClient.post<void>('/auth/logout');
}
