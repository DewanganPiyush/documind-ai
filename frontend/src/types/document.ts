export type DocumentStatus = 'UPLOADED' | 'PROCESSING' | 'COMPLETED' | 'FAILED';

export type DocumentSortField =
  | 'createdAt'
  | 'updatedAt'
  | 'originalFilename'
  | 'sizeBytes'
  | 'status';

export type SortDirection = 'asc' | 'desc';

export type DocumentSort = `${DocumentSortField},${SortDirection}`;

export interface DocumentUploadResponse {
  readonly id: string;
  readonly originalFilename: string;
  readonly sizeBytes: number;
  readonly status: DocumentStatus;
  readonly createdAt: string;
}

export interface DocumentSummary {
  readonly id: string;
  readonly originalFilename: string;
  readonly sizeBytes: number;
  readonly status: DocumentStatus;
  readonly pageCount: number | null;
  readonly chunkCount: number | null;
  readonly embeddingModel: string | null;
  readonly reindexRequired: boolean;
  readonly failureReason: string | null;
  readonly createdAt: string;
  readonly updatedAt: string;
}

export interface DocumentDetail {
  readonly id: string;
  readonly originalFilename: string;
  readonly sizeBytes: number;
  readonly status: DocumentStatus;
  readonly pageCount: number | null;
  readonly chunkCount: number | null;
  readonly embeddingModel: string | null;
  readonly reindexRequired: boolean;
  readonly processingAttempts: number;
  readonly failureReason: string | null;
  readonly processingStartedAt: string | null;
  readonly processingCompletedAt: string | null;
  readonly createdAt: string;
  readonly updatedAt: string;
}

export interface DocumentStatusResponse {
  readonly id: string;
  readonly status: DocumentStatus;
  readonly failureReason: string | null;
  readonly updatedAt: string;
}

export interface DocumentListParams {
  readonly page?: number;
  readonly size?: number;
  readonly status?: DocumentStatus;
  readonly sort?: DocumentSort;
}
