import { BatchTable, StepStatus } from '../../services/api';

export type StepKey = 'metadata' | 'labeling' | 'resolution' | 'documents';

export const STEPS: readonly { key: StepKey; label: string }[] = [
  { key: 'metadata', label: 'Metadata harvest' },
  { key: 'labeling', label: 'Agent labeling' },
  { key: 'resolution', label: 'Answer resolution' },
  { key: 'documents', label: 'Documents' },
];

/**
 * The client-side loop over the flow. `idle`: nothing gets started; `running`: starts the next item whenever the
 * backend is free; `waiting-answers`: armed, but only tables waiting for human answers are left.
 */
export type ChainState = 'idle' | 'running' | 'waiting-answers';

export interface StepView {
  key: StepKey;
  label: string;
  status: StepStatus;
  /** One short line under the label: stage, progress, or counts. */
  detail: string;
  /** Work of this step runs right now. */
  active: boolean;
}

/** A batch table plus what its agent runs of the current generation cost. */
export interface TableRow extends BatchTable {
  key: string;
  runCount: number;
  /** Prompt plus completion tokens. */
  tokens: number;
  cachedTokens: number;
}
