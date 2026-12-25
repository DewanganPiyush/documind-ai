export interface RecentConversation {
  readonly id: string;
  readonly title: string;
  readonly documentId: string | null;
  readonly documentName: string | null;
  readonly updatedAt: string;
}

export interface DashboardSummary {
  readonly totalDocuments: number;
  readonly completedDocuments: number;
  readonly processingDocuments: number;
  readonly failedDocuments: number;
  readonly totalConversations: number;
  readonly recentConversations: readonly RecentConversation[];
}
