import { BatchTable, Overview } from '../../../services/api';
import { tableKey } from '../../../shared/util/table-key';

/** The next thing the armed flow should start, once the backend is free. */
export type FlowAction =
  | { kind: 'harvest' }
  | { kind: 'label'; table: BatchTable }
  | { kind: 'resolve'; table: BatchTable }
  | { kind: 'documents' }
  | { kind: 'wait-answers'; waiting: number }
  | { kind: 'done'; failedTables: number; documentsFailed: boolean }
  | { kind: 'stop'; reason: string };

export interface DecideInput {
  overview: Overview;
  /** Every table of the generation, in run order (parents first). */
  tables: readonly BatchTable[];
  /** Attempt keys started in this chain; each is tried once so a failing item cannot loop. */
  attempted: ReadonlySet<string>;
  /** The admin asked for a fresh metadata harvest. */
  reharvest: boolean;
}

export const attemptKey = {
  harvest: 'harvest',
  documents: 'documents',
  label: (t: BatchTable) => `label:${tableKey(t)}`,
  /** A table may be resolved again in a later round, so the round is part of the key. */
  resolve: (t: BatchTable) => `resolve:${tableKey(t)}:${t.resolveRounds}`,
};

/**
 * Walks the four steps in order and returns the first thing left to do: metadata harvest, then labeling each
 * `not_run`/`failed` table parents first, then resolving each `ready` table, then documents. Tables waiting for
 * answers pause the flow before documents.
 */
export function decideNext({ overview, tables, attempted, reharvest }: DecideInput): FlowAction {
  const metadata = overview.metadata.status;
  if (reharvest) return { kind: 'harvest' };
  if (metadata === 'not_run' || metadata === 'failed') {
    return attempted.has(attemptKey.harvest)
      ? { kind: 'stop', reason: 'Metadata harvest failed. Check the backend log, then start again.' }
      : { kind: 'harvest' };
  }

  const toLabel = tables.find(
    (t) => (t.status === 'not_run' || t.status === 'failed') && !attempted.has(attemptKey.label(t)),
  );
  if (toLabel) return { kind: 'label', table: toLabel };

  const toResolve = tables.find((t) => t.status === 'ready' && !attempted.has(attemptKey.resolve(t)));
  if (toResolve) return { kind: 'resolve', table: toResolve };

  const waiting = tables.filter((t) => t.status === 'waiting').length;
  if (waiting > 0) return { kind: 'wait-answers', waiting };

  const docs = overview.documents.status;
  if ((docs === 'todo' || docs === 'failed') && !attempted.has(attemptKey.documents)) return { kind: 'documents' };

  return {
    kind: 'done',
    failedTables: tables.filter((t) => t.status === 'failed').length,
    documentsFailed: docs === 'failed',
  };
}

/** What went wrong in a finished flow, for its notice: "2 tables failed, document generation failed". */
export function flowErrors(done: { failedTables: number; documentsFailed: boolean }): string {
  const parts: string[] = [];
  if (done.failedTables) parts.push(`${done.failedTables} table${done.failedTables === 1 ? '' : 's'} failed`);
  if (done.documentsFailed) parts.push('document generation failed');
  return parts.join(', ');
}
