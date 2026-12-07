import { DocumentRun } from './documents.models';
import { HarvestRun } from './harvest.models';

/** Status of one flow step, as `GET /api/pipeline` reports it. */
export type StepStatus = 'locked' | 'todo' | 'running' | 'done' | 'failed' | 'not_run';

/** What holds the backend's single batch slot right now. Table and mode only for an agent run. */
export interface Busy {
  kind: 'harvest' | 'agent' | 'documents';
  runId: number;
  schema: string | null;
  relation: string | null;
  mode: 'harvest' | 'resolve' | null;
}

export interface Overview {
  datasource: string;
  busy: Busy | null;
  metadata: { status: StepStatus; run: HarvestRun | null };
  labeling: { status: StepStatus; total: number; counts: Record<string, number> };
  resolution: { status: StepStatus; openQuestions: number; waiting: number; ready: number; exhausted: number };
  documents: { status: StepStatus; finished: number; run: DocumentRun | null };
}
