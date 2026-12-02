import { z } from 'zod';

export const AuthStatusSchema = z.object({
  needsAdminBootstrap: z.boolean(),
  engineVersion: z.string(),
});

export const AuthTokenResponseSchema = z.object({
  token: z.string(),
  username: z.string(),
  role: z.enum(['ADMIN', 'READ_WRITE', 'READ_ONLY']),
  expiresAtMs: z.number(),
});

export const DatabaseSummarySchema = z.object({
  name: z.string(),
  tableCount: z.number(),
  sizeBytes: z.number(),
  totalPages: z.number(),
  currentLsn: z.number(),
});

export const ColumnMetadataSchema = z.object({
  name: z.string(),
  type: z.string(),
  nullable: z.boolean(),
  primaryKey: z.boolean(),
  unique: z.boolean(),
  maxLength: z.number().optional(),
  defaultValue: z.string().nullable().optional(),
});

export const IndexMetadataSchema = z.object({
  name: z.string(),
  tableName: z.string(),
  columnNames: z.array(z.string()),
  unique: z.boolean(),
  primaryKey: z.boolean(),
  rootPageId: z.number(),
});

export const TableSummarySchema = z.object({
  name: z.string(),
  rowCount: z.number(),
  schemaVersion: z.number(),
  firstHeapPageId: z.number(),
  lastHeapPageId: z.number(),
  createdAtMs: z.number(),
  columns: z.array(ColumnMetadataSchema),
  indexes: z.array(IndexMetadataSchema),
});

export const QueryResultSchema = z.object({
  sessionId: z.string().optional(),
  database: z.string().optional(),
  activeTxId: z.number().nullable().optional(),
  columns: z.array(z.object({ name: z.string(), type: z.string() })),
  rows: z.array(z.array(z.unknown())),
  affectedRows: z.number(),
  executionDurationMs: z.number(),
  rowsExamined: z.number(),
  rowsReturned: z.number(),
  indexUsed: z.string().nullable().optional(),
  memoryUsedBytes: z.number(),
  explainPlan: z.array(z.string()),
  message: z.string(),
});

export const BTreeSnapshotSchema = z.object({
  rootPageId: z.number(),
  height: z.number(),
  totalEntries: z.number(),
  leafPages: z.number(),
  internalPages: z.number(),
  truncated: z.boolean(),
  nodes: z.array(
    z.object({
      pageId: z.number(),
      nodeType: z.string(),
      level: z.number(),
      parentPageId: z.number(),
      prevLeafPageId: z.number(),
      nextLeafPageId: z.number(),
      keyCount: z.number(),
      keys: z.array(z.string()),
      childPageIds: z.array(z.number()),
      fillBytes: z.number(),
      capacityBytes: z.number(),
    }),
  ),
});

export type AuthStatus = z.infer<typeof AuthStatusSchema>;
export type AuthTokenResponse = z.infer<typeof AuthTokenResponseSchema>;
export type DatabaseSummary = z.infer<typeof DatabaseSummarySchema>;
export type TableSummary = z.infer<typeof TableSummarySchema>;
export type ColumnMetadata = z.infer<typeof ColumnMetadataSchema>;
export type IndexMetadata = z.infer<typeof IndexMetadataSchema>;
export type QueryResultData = z.infer<typeof QueryResultSchema>;
export type BTreeSnapshot = z.infer<typeof BTreeSnapshotSchema>;

export interface EngineMetrics {
  database: string;
  engineVersion: string;
  uptimeMs: number;
  wirePort: number;
  databaseCount: number;
  tableCount: number;
  databaseSizeBytes: number;
  activeSessions: number;
  activeTransactions: number;
  activeLocks: number;
  deadlockCount: number;
  avgQueryLatencyMs: number;
  recentQueryCount: number;
  sessions: Array<{
    sessionId: string;
    username: string;
    role: string;
    currentDatabase: string;
    activeTxId: number | null;
    connectedAtMs: number;
    lastStatement: string;
  }>;
  bufferPool: {
    capacity: number;
    usedFrames: number;
    pinnedFrames: number;
    dirtyFrames: number;
    hits: number;
    misses: number;
    hitRatio: number;
    evictions: number;
    flushes: number;
    totalDiskPages: number;
  };
  wal: {
    currentSegment: string;
    currentLsn: number;
    flushedLsn: number;
    lastCheckpointLsn: number;
    segmentCount: number;
    totalWalBytes: number;
    syncOnCommit: boolean;
  };
}

export interface LogEntry {
  id: number;
  timestampMs: number;
  level: 'INFO' | 'WARN' | 'ERROR';
  category: string;
  database: string;
  message: string;
}

export interface QueryHistoryEntry {
  id: number;
  timestampMs: number;
  database: string;
  username: string;
  sql: string;
  success: boolean;
  durationMs: number;
  rowsReturned: number;
  affectedRows: number;
  indexUsed: string | null;
  errorMessage: string | null;
}

export interface RuntimeSettings {
  pageSize: number;
  bufferPoolPages: number;
  walSegmentMaxBytes: number;
  syncOnCommit: boolean;
  lockTimeoutMs: number;
  queryTimeoutMs: number;
  maxQueryRows: number;
  maxConnections: number;
}
