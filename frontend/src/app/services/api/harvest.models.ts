export type HarvestStatus = 'running' | 'done' | 'failed';

/** Metadata harvest stages, in the order the backend runs them. */
export const HARVEST_STAGES = ['catalog', 'statistics', 'query_mining', 'profiling', 'edges'] as const;
export type HarvestStage = (typeof HARVEST_STAGES)[number];

export interface HarvestRun {
  id: number;
  datasource: string;
  status: HarvestStatus;
  /** The stage running, or the last one reached. */
  stage: string | null;
  error: string | null;
  startedAt: string | null;
  finishedAt: string | null;
}

export interface HarvestStarted {
  harvestRunId: number;
}
