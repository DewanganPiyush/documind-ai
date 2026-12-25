import { beforeEach, describe, expect, it, vi } from 'vitest';
import { API_TIMEOUTS, apiClient } from './client';
import * as conversationApi from './conversationApi';

describe('conversationApi', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  it('calls create, list, getDetail, getMessages, and remove with expected paths and params', async () => {
    const controller = new AbortController();
    const postSpy = vi.spyOn(apiClient, 'post').mockResolvedValue({ data: { id: 'c1' } });
    const getSpy = vi.spyOn(apiClient, 'get').mockResolvedValue({ data: { content: [] } });
    const deleteSpy = vi.spyOn(apiClient, 'delete').mockResolvedValue({ data: undefined });

    await conversationApi.create({ title: 'Policy Q&A', documentId: 'd1' });
    expect(postSpy).toHaveBeenCalledWith('/conversations', {
      title: 'Policy Q&A',
      documentId: 'd1',
    });

    await conversationApi.list(1, 20, controller.signal);
    expect(getSpy).toHaveBeenCalledWith('/conversations', {
      params: { page: 1, size: 20 },
      signal: controller.signal,
    });

    await conversationApi.getDetail('c/1', controller.signal);
    expect(getSpy).toHaveBeenCalledWith('/conversations/c%2F1', { signal: controller.signal });

    await conversationApi.getMessages('c1', 2, 50, controller.signal);
    expect(getSpy).toHaveBeenCalledWith('/conversations/c1/messages', {
      params: { page: 2, size: 50 },
      signal: controller.signal,
    });

    await conversationApi.remove('c1');
    expect(deleteSpy).toHaveBeenCalledWith('/conversations/c1');
  });

  it('uses the dedicated 150s chat timeout and forwards AbortSignal on askQuestion', async () => {
    const controller = new AbortController();
    const postSpy = vi.spyOn(apiClient, 'post').mockResolvedValue({
      data: { userMessage: { id: 'm1' }, assistantMessage: { id: 'm2' } },
    });

    await conversationApi.askQuestion('c1', { question: 'How many leave days?' }, controller.signal);
    expect(postSpy).toHaveBeenCalledWith(
      '/conversations/c1/messages',
      { question: 'How many leave days?' },
      { timeout: API_TIMEOUTS.chat, signal: controller.signal },
    );
    expect(API_TIMEOUTS.chat).toBe(150_000);
  });
});
