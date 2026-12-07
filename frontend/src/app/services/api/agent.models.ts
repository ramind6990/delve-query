export type TableStatus = 'not_run' | 'running' | 'waiting' | 'ready' | 'exhausted' | 'failed' | 'done';
export type RunMode = 'harvest' | 'resolve';
export type RunStatus = 'running' | 'done' | 'escalated' | 'failed';
export type BatchStep = 'labeling' | 'resolution';

/** One table of the current generation as the batch flow sees it (`batch_table`). */
export interface BatchTable {
  schemaName: string;
  relationName: string;
  level: number;
  kind: string;
  columnCount: number;
  status: TableStatus;
  lastRunId: number | null;
  lastRunMode: RunMode | null;
  lastRunStatus: RunStatus | null;
  open: number;
  answered: number;
  dismissed: number;
  resolved: number;
  resolveRounds: number;
  updatedAt: string | null;
}

/** An agent run with its JSON fields parsed, plus its table's current row. */
export interface RunView {
  id: number;
  schemaName: string;
  relationName: string;
  mode: RunMode;
  status: RunStatus;
  model: string | null;
  llmCalls: number;
  toolCalls: number;
  validationRetries: number;
  promptTokens: number;
  completionTokens: number;
  cachedTokens: number;
  violations: unknown;
  error: string | null;
  result: unknown;
  harvestRunId: number | null;
  startedAt: string | null;
  finishedAt: string | null;
  table: BatchTable | null;
}

export interface AgentRunStarted {
  runId: number;
}
