import { beforeEach, describe, expect, it, vi } from 'vitest';
import { apiClient } from './client';
import * as dashboardApi from './dashboardApi';

describe('dashboardApi', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  it('retrieves dashboard summary and forwards AbortSignal', async () => {
    const controller = new AbortController();
    const expectedSummary = {
      totalDocuments: 5,
      completedDocuments: 3,
      processingDocuments: 1,
      failedDocuments: 1,
      totalConversations: 2,
      recentConversations: [
        {
          id: 'c-1',
          title: 'Travel Policy',
          documentId: 'd-1',
          documentName: 'travel.pdf',
          updatedAt: '2026-12-26T00:00:00Z',
        },
      ],
    };
    const getSpy = vi.spyOn(apiClient, 'get').mockResolvedValue({ data: expectedSummary });

    const result = await dashboardApi.getSummary(controller.signal);

    expect(getSpy).toHaveBeenCalledWith('/dashboard/summary', { signal: controller.signal });
    expect(result).toEqual(expectedSummary);
  });
});
