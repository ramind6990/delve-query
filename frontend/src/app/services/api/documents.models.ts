export type DocumentStatus = 'running' | 'done' | 'failed';

export interface DocumentRun {
  id: number;
  datasource: string;
  harvestRunId: number | null;
  status: DocumentStatus;
  model: string | null;
  tables: number;
  columns: number;
  /** Tables of the generation left out because the agent is not done with them. */
  skipped: string[] | null;
  promptTokens: number;
  error: string | null;
  startedAt: string | null;
  finishedAt: string | null;
}

export interface DocumentRunStarted {
  documentRunId: number;
}
