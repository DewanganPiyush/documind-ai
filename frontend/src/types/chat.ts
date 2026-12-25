export type MessageRole = 'USER' | 'ASSISTANT';

/** Server-validated source chunk snapshot; index preserves the original 1-based prompt number. */
export interface CitationSource {
  readonly index: number;
  readonly documentId: string;
  readonly documentName: string;
  readonly pageStart: number;
  readonly pageEnd: number;
  readonly similarity: number;
  readonly snippet: string;
}

export interface Conversation {
  readonly id: string;
  readonly title: string;
  readonly documentId: string | null;
  readonly documentName: string | null;
  readonly createdAt: string;
  readonly updatedAt: string;
}

export interface ChatMessage {
  readonly id: string;
  readonly role: MessageRole;
  readonly content: string;
  readonly answerFound: boolean | null;
  readonly sources: readonly CitationSource[] | null;
  readonly createdAt: string;
}

export interface CreateConversationRequest {
  readonly title?: string;
  readonly documentId?: string | null;
}

export interface AskQuestionRequest {
  readonly question: string;
}

export interface AskQuestionResponse {
  readonly userMessage: ChatMessage;
  readonly assistantMessage: ChatMessage;
}
