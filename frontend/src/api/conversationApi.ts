import type {
  AskQuestionRequest,
  AskQuestionResponse,
  ChatMessage,
  Conversation,
  CreateConversationRequest,
  PageResponse,
} from '../types';
import { API_TIMEOUTS, apiClient } from './client';

export async function create(request: CreateConversationRequest): Promise<Conversation> {
  const response = await apiClient.post<Conversation>('/conversations', request);
  return response.data;
}

export async function list(
  page = 0,
  size = 20,
  signal?: AbortSignal,
): Promise<PageResponse<Conversation>> {
  const response = await apiClient.get<PageResponse<Conversation>>('/conversations', {
    params: { page, size },
    signal,
  });
  return response.data;
}

export async function getDetail(id: string, signal?: AbortSignal): Promise<Conversation> {
  const response = await apiClient.get<Conversation>(`/conversations/${encodeURIComponent(id)}`, {
    signal,
  });
  return response.data;
}

export async function getMessages(
  id: string,
  page = 0,
  size = 50,
  signal?: AbortSignal,
): Promise<PageResponse<ChatMessage>> {
  const response = await apiClient.get<PageResponse<ChatMessage>>(
    `/conversations/${encodeURIComponent(id)}/messages`,
    {
      params: { page, size },
      signal,
    },
  );
  return response.data;
}

/** Submits a question with the dedicated 150s timeout. Never automatically retried. */
export async function askQuestion(
  id: string,
  request: AskQuestionRequest,
  signal?: AbortSignal,
): Promise<AskQuestionResponse> {
  const response = await apiClient.post<AskQuestionResponse>(
    `/conversations/${encodeURIComponent(id)}/messages`,
    request,
    {
      timeout: API_TIMEOUTS.chat,
      signal,
    },
  );
  return response.data;
}

export async function remove(id: string): Promise<void> {
  await apiClient.delete<void>(`/conversations/${encodeURIComponent(id)}`);
}
