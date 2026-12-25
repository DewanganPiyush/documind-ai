import type { DashboardSummary } from '../types';
import { apiClient } from './client';

export async function getSummary(signal?: AbortSignal): Promise<DashboardSummary> {
  const response = await apiClient.get<DashboardSummary>('/dashboard/summary', { signal });
  return response.data;
}
