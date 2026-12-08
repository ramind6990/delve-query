import { BatchTable, Overview, StepStatus, TableStatus } from '../../../services/api';
import { attemptKey, decideNext, flowErrors } from './flow-decide';

function table(relationName: string, status: TableStatus, resolveRounds = 0): BatchTable {
  return {
    schemaName: 'public', relationName, level: 0, kind: 'table', columnCount: 3, status,
    lastRunId: null, lastRunMode: null, lastRunStatus: null,
    open: 0, answered: 0, dismissed: 0, resolved: 0, resolveRounds, updatedAt: null,
  };
}

function overview(metadata: StepStatus, documents: StepStatus = 'locked'): Overview {
  return {
    datasource: 'ds', busy: null,
    metadata: { status: metadata, run: null },
    labeling: { status: 'todo', total: 0, counts: {} },
    resolution: { status: 'todo', openQuestions: 0, waiting: 0, ready: 0, exhausted: 0 },
    documents: { status: documents, finished: 0, run: null },
  };
}

const none = new Set<string>();

describe('decideNext', () => {
  it('harvests metadata first', () => {
    expect(decideNext({ overview: overview('not_run'), tables: [], attempted: none, reharvest: false }))
      .toEqual({ kind: 'harvest' });
  });

  it('stops when the harvest of this chain failed', () => {
    const action = decideNext({
      overview: overview('failed'), tables: [], attempted: new Set([attemptKey.harvest]), reharvest: false,
    });
    expect(action.kind).toBe('stop');
  });

  it('re-harvests on request even when everything is done', () => {
    expect(decideNext({ overview: overview('done', 'done'), tables: [], attempted: none, reharvest: true }).kind)
      .toBe('harvest');
  });

  it('labels tables in order, skipping ones already tried in this chain', () => {
    const tables = [table('a', 'done'), table('b', 'failed'), table('c', 'not_run')];
    const first = decideNext({ overview: overview('done'), tables, attempted: none, reharvest: false });
    expect(first).toEqual({ kind: 'label', table: tables[1] });

    const next = decideNext({
      overview: overview('done'), tables, attempted: new Set([attemptKey.label(tables[1])]), reharvest: false,
    });
    expect(next).toEqual({ kind: 'label', table: tables[2] });
  });

  it('resolves ready tables after labeling, once per round', () => {
    const ready = table('a', 'ready', 1);
    expect(decideNext({ overview: overview('done'), tables: [ready], attempted: none, reharvest: false }))
      .toEqual({ kind: 'resolve', table: ready });

    const tried = new Set([attemptKey.resolve(table('a', 'ready', 0))]);
    expect(decideNext({ overview: overview('done'), tables: [ready], attempted: tried, reharvest: false }).kind)
      .toBe('resolve');
  });

  it('waits for answers before documents', () => {
    const tables = [table('a', 'waiting'), table('b', 'done')];
    expect(decideNext({ overview: overview('done', 'todo'), tables, attempted: none, reharvest: false }))
      .toEqual({ kind: 'wait-answers', waiting: 1 });
  });

  it('generates documents last, then is done', () => {
    const tables = [table('a', 'done'), table('b', 'exhausted')];
    expect(decideNext({ overview: overview('done', 'todo'), tables, attempted: none, reharvest: false }))
      .toEqual({ kind: 'documents' });
    expect(decideNext({ overview: overview('done', 'done'), tables, attempted: none, reharvest: false }))
      .toEqual({ kind: 'done', failedTables: 0, documentsFailed: false });
  });

  it('is done with errors when document generation of this chain failed', () => {
    const tables = [table('a', 'done'), table('b', 'failed')];
    const tried = new Set([attemptKey.documents, attemptKey.label(tables[1])]);
    expect(decideNext({ overview: overview('done', 'failed'), tables, attempted: tried, reharvest: false }))
      .toEqual({ kind: 'done', failedTables: 1, documentsFailed: true });
  });

  it('names what failed in a finished flow', () => {
    expect(flowErrors({ failedTables: 0, documentsFailed: true })).toBe('document generation failed');
    expect(flowErrors({ failedTables: 2, documentsFailed: true })).toBe('2 tables failed, document generation failed');
    expect(flowErrors({ failedTables: 1, documentsFailed: false })).toBe('1 table failed');
  });
});
