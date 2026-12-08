import { computed, effect, inject } from '@angular/core';
import { patchState, signalStore, withComputed, withHooks, withMethods, withState } from '@ngrx/signals';
import { firstValueFrom } from 'rxjs';

import { apiErrorMessage, isConflict } from '../../../core/http/api-error';
import { NoticeStore } from '../../../core/notices/notice.store';
import {
  AgentApi,
  BatchTable,
  Busy,
  DocumentsApi,
  HARVEST_STAGES,
  HarvestApi,
  Overview,
  PipelineApi,
  RunView,
} from '../../../services/api';
import { formatAgo, humanize } from '../../../shared/util/format';
import { tableKey } from '../../../shared/util/table-key';
import { ChainState, STEPS, StepKey, StepView, TableRow } from '../flow.models';
import { FlowAction, attemptKey, decideNext, flowErrors } from './flow-decide';

/** Poll intervals: something runs or the chain is armed / waiting for answers / nothing going on. */
const POLL_BUSY_MS = 2000;
const POLL_WAITING_MS = 5000;
const POLL_IDLE_MS = 10000;
const RUN_LIST_LIMIT = 500;
/** The armed loop survives a page reload in the same tab. */
const CHAIN_STORAGE_KEY = 'delveq.flow.chain';

type SavedChain = Pick<FlowState, 'chain' | 'attempted' | 'reharvestRequested'>;

function loadChain(): SavedChain | null {
  try {
    const saved = JSON.parse(sessionStorage.getItem(CHAIN_STORAGE_KEY) ?? 'null') as SavedChain | null;
    if (!saved || (saved.chain !== 'running' && saved.chain !== 'waiting-answers')) return null;
    return {
      chain: saved.chain,
      attempted: Array.isArray(saved.attempted) ? saved.attempted.filter((a) => typeof a === 'string') : [],
      reharvestRequested: saved.reharvestRequested === true,
    };
  } catch {
    return null;
  }
}

function saveChain(chain: SavedChain): void {
  if (chain.chain === 'idle') sessionStorage.removeItem(CHAIN_STORAGE_KEY);
  else sessionStorage.setItem(CHAIN_STORAGE_KEY, JSON.stringify(chain));
}

interface FlowState {
  overview: Overview | null;
  /** Every table of the generation, in run order. */
  labelingTables: BatchTable[];
  /** Tables with questions: waiting, ready, running, exhausted. */
  resolutionTables: BatchTable[];
  /** Agent runs, latest first. */
  runs: RunView[];
  /** The agent run going on now, refreshed every poll. */
  activeRun: RunView | null;
  /** The last run of the table picked in a list. */
  selectedRun: RunView | null;
  selectedTable: string | null;
  /** The step the admin clicked; null follows the work. */
  selectedStep: StepKey | null;
  chain: ChainState;
  attempted: string[];
  reharvestRequested: boolean;
  connected: boolean;
  loaded: boolean;
  /** Ticks with every poll, so running durations refresh. */
  now: number;
}

const initialState: FlowState = {
  overview: null,
  labelingTables: [],
  resolutionTables: [],
  runs: [],
  activeRun: null,
  selectedRun: null,
  selectedTable: null,
  selectedStep: null,
  chain: 'idle',
  attempted: [],
  reharvestRequested: false,
  connected: true,
  loaded: false,
  now: Date.now(),
};

function busyStep(busy: Busy | null | undefined): StepKey | null {
  if (!busy) return null;
  if (busy.kind === 'harvest') return 'metadata';
  if (busy.kind === 'documents') return 'documents';
  return busy.mode === 'resolve' ? 'resolution' : 'labeling';
}

function busyKey(busy: Busy | null | undefined): string {
  return busy ? `${busy.kind}:${busy.runId}` : '';
}

/** Changes whenever a table may have changed state, so lists are fetched again only then. */
function changeKey(o: Overview | null): string {
  if (!o) return '';
  return [busyKey(o.busy), o.metadata.run?.id, o.metadata.status, JSON.stringify(o.labeling.counts),
    o.resolution.openQuestions, o.documents.status, o.documents.run?.id].join('|');
}

function stepDetail(key: StepKey, o: Overview, now: number): string {
  if (key !== 'metadata' && o.metadata.status === 'running') return 'waits for metadata';
  switch (key) {
    case 'metadata': {
      const run = o.metadata.run;
      if (o.metadata.status === 'running' && run) {
        const index = HARVEST_STAGES.indexOf(run.stage as (typeof HARVEST_STAGES)[number]);
        return `${humanize(run.stage)} ${index + 1}/${HARVEST_STAGES.length}`;
      }
      if (o.metadata.status === 'done') return `done ${formatAgo(run?.finishedAt, now)}`;
      return o.metadata.status === 'failed' ? 'failed' : 'not run yet';
    }
    case 'labeling': {
      const { total, counts } = o.labeling;
      if (total === 0) return 'no tables yet';
      const pending = (counts['not_run'] ?? 0) + (counts['failed'] ?? 0) + (counts['running'] ?? 0);
      const failed = counts['failed'] ?? 0;
      return `${total - pending} / ${total} labeled${failed ? ` · ${failed} failed` : ''}`;
    }
    case 'resolution': {
      const r = o.resolution;
      if (r.waiting + r.ready === 0) return r.exhausted ? `${r.exhausted} exhausted` : 'nothing to resolve';
      return `${r.waiting} waiting · ${r.ready} ready`;
    }
    case 'documents': {
      const d = o.documents;
      if (d.status === 'locked') return 'needs a finished table';
      if (d.status === 'running') return 'generating…';
      if (d.run && d.status === 'done') return `${d.run.tables} tables · ${d.run.columns} columns`;
      return `${d.finished} tables ready`;
    }
  }
}

/** Sums the current generation's agent runs per table; the active run overrides its listed copy. */
function toRows(tables: BatchTable[], runs: RunView[], active: RunView | null): TableRow[] {
  const all = active ? [active, ...runs.filter((r) => r.id !== active.id)] : runs;
  const lastRunIds = new Set(tables.map((t) => t.lastRunId).filter((id) => id != null));
  const generation = all.find((r) => lastRunIds.has(r.id))?.harvestRunId ?? null;
  const byTable = new Map<string, { runCount: number; tokens: number; cachedTokens: number }>();
  for (const r of all) {
    if (generation == null || r.harvestRunId !== generation) continue;
    const key = tableKey(r);
    const sum = byTable.get(key) ?? { runCount: 0, tokens: 0, cachedTokens: 0 };
    sum.runCount++;
    sum.tokens += r.promptTokens + r.completionTokens;
    sum.cachedTokens += r.cachedTokens;
    byTable.set(key, sum);
  }
  return tables.map((t) => {
    const key = tableKey(t);
    return { ...t, key, ...(byTable.get(key) ?? { runCount: 0, tokens: 0, cachedTokens: 0 }) };
  });
}

/**
 * The harvest flow: polls the backend, holds the step and table state, and drives the client-side loop that starts
 * one item at a time (the backend runs one thing at a time and does not loop over tables itself). Root-provided, so
 * the loop keeps going while the admin is on another page (answering questions, say).
 */
export const FlowStore = signalStore(
  { providedIn: 'root' },
  withState(initialState),
  withComputed((store) => {
    const busy = computed(() => store.overview()?.busy ?? null);
    const activeStep = computed(() => busyStep(busy()));
    const steps = computed<StepView[]>(() => {
      const o = store.overview();
      if (!o) return STEPS.map((s) => ({ ...s, status: 'locked', detail: '', active: false }));
      return STEPS.map((s) => ({
        ...s,
        status: o[s.key].status,
        detail: stepDetail(s.key, o, store.now()),
        active: activeStep() === s.key,
      }));
    });
    const firstOpenStep = computed(
      () => steps().find((s) => s.status !== 'done' && s.status !== 'locked')?.key ?? 'metadata',
    );
    const tableRows = computed(() => toRows(store.labelingTables(), store.runs(), store.activeRun()));
    const resolutionRows = computed(() => toRows(store.resolutionTables(), store.runs(), store.activeRun()));
    return {
      busy,
      activeStep,
      steps,
      /** The step panel on screen: the admin's pick, else the step at work, else the first unfinished one. */
      viewStep: computed<StepKey>(() => store.selectedStep() ?? activeStep() ?? firstOpenStep()),
      tableRows,
      resolutionRows,
      /** The run shown in the detail card: the picked table's, else the one going on. */
      detailRun: computed(() => store.selectedRun() ?? store.activeRun()),
      busyTableKey: computed(() => {
        const b = busy();
        return b?.kind === 'agent' && b.schema && b.relation ? `${b.schema}.${b.relation}` : null;
      }),
      totals: computed(() =>
        tableRows().reduce(
          (sum, r) => ({ tokens: sum.tokens + r.tokens, cachedTokens: sum.cachedTokens + r.cachedTokens }),
          { tokens: 0, cachedTokens: 0 },
        ),
      ),
      everythingDone: computed(() => steps().every((s) => s.status === 'done')),
    };
  }),
  withMethods((store) => {
    const pipelineApi = inject(PipelineApi);
    const harvestApi = inject(HarvestApi);
    const agentApi = inject(AgentApi);
    const documentsApi = inject(DocumentsApi);
    const notices = inject(NoticeStore);

    let timer: ReturnType<typeof setTimeout> | undefined;
    let ticking = false;
    let stopped = false;
    /** Set when something was just started: poll again soon to see it running. */
    let soon = false;

    async function refreshTables(): Promise<BatchTable[]> {
      const [labeling, resolution] = await Promise.all([
        firstValueFrom(agentApi.tables('labeling')),
        firstValueFrom(agentApi.tables('resolution')),
      ]);
      patchState(store, { labelingTables: labeling, resolutionTables: resolution });
      return labeling;
    }

    async function refreshRuns(): Promise<void> {
      patchState(store, { runs: await firstValueFrom(agentApi.runs({ limit: RUN_LIST_LIMIT })) });
    }

    async function refreshSelectedRun(): Promise<void> {
      const key = store.selectedTable();
      const table = store.labelingTables().find((t) => tableKey(t) === key);
      const id = table?.lastRunId;
      patchState(store, { selectedRun: id == null ? null : await firstValueFrom(agentApi.run(id)) });
    }

    function schedule(ms: number): void {
      clearTimeout(timer);
      if (!stopped) timer = setTimeout(() => void tick(), ms);
    }

    function nextInterval(): number {
      if (store.busy()) return POLL_BUSY_MS;
      if (store.chain() === 'running') return POLL_BUSY_MS;
      if (store.chain() === 'waiting-answers') return POLL_WAITING_MS;
      return POLL_IDLE_MS;
    }

    function markAttempted(key: string): void {
      patchState(store, { attempted: [...store.attempted(), key] });
    }

    /** Starts what `decideNext` asks for. Returns true when something was started. */
    async function perform(action: FlowAction): Promise<boolean> {
      switch (action.kind) {
        case 'harvest':
          markAttempted(attemptKey.harvest);
          patchState(store, { reharvestRequested: false });
          await firstValueFrom(harvestApi.start());
          notices.push('info', 'Metadata harvest started.');
          return true;
        case 'label':
          markAttempted(attemptKey.label(action.table));
          await firstValueFrom(agentApi.start(action.table.schemaName, action.table.relationName, 'harvest'));
          return true;
        case 'resolve':
          markAttempted(attemptKey.resolve(action.table));
          await firstValueFrom(agentApi.start(action.table.schemaName, action.table.relationName, 'resolve'));
          return true;
        case 'documents':
          markAttempted(attemptKey.documents);
          await firstValueFrom(documentsApi.start());
          notices.push('info', 'Document generation started.');
          return true;
        case 'wait-answers':
          if (store.chain() !== 'waiting-answers') {
            notices.push('warning', `Paused: ${action.waiting} table(s) wait for answers in the Questions tab.`);
          }
          patchState(store, { chain: 'waiting-answers' });
          return false;
        case 'done':
          patchState(store, { chain: 'idle' });
          if (action.failedTables || action.documentsFailed) {
            notices.push('danger', `Flow finished with errors: ${flowErrors(action)}. Continue retries.`);
          } else {
            notices.push('success', 'Flow finished.');
          }
          return false;
        case 'stop':
          patchState(store, { chain: 'idle' });
          notices.push('danger', action.reason);
          return false;
      }
    }

    /** With the chain armed and the backend free: decide on fresh tables and start the next item. */
    async function advance(overview: Overview): Promise<void> {
      const tables = await refreshTables();
      const action = decideNext({
        overview,
        tables,
        attempted: new Set(store.attempted()),
        reharvest: store.reharvestRequested(),
      });
      try {
        if (await perform(action)) {
          patchState(store, { chain: 'running' });
          soon = true;
        }
      } catch (error) {
        notices.push(isConflict(error) ? 'warning' : 'danger', apiErrorMessage(error));
        if (!isConflict(error)) patchState(store, { chain: 'idle' });
      }
    }

    async function tick(): Promise<void> {
      if (ticking) return;
      ticking = true;
      try {
        const previous = store.overview();
        const overview = await firstValueFrom(pipelineApi.overview());
        if (!store.connected()) notices.push('success', 'Backend reachable again.');
        patchState(store, { overview, connected: true, now: Date.now() });

        if (!store.loaded() || changeKey(previous) !== changeKey(overview)) {
          await Promise.all([refreshTables(), refreshRuns()]);
          patchState(store, { loaded: true });
          if (store.selectedTable()) await refreshSelectedRun();
        }

        const busy = overview.busy;
        if (busy?.kind === 'agent') {
          const run = await firstValueFrom(agentApi.run(busy.runId));
          patchState(store, { activeRun: run });
          if (store.selectedRun()?.id === run.id) patchState(store, { selectedRun: run });
        } else if (store.activeRun()) {
          patchState(store, { activeRun: null });
        }

        if (store.chain() !== 'idle' && !busy) await advance(overview);
      } catch (error) {
        if (store.connected()) notices.push('danger', apiErrorMessage(error));
        patchState(store, { connected: false });
      } finally {
        ticking = false;
        schedule(soon ? 300 : nextInterval());
        soon = false;
      }
    }

    function arm(): void {
      patchState(store, { chain: 'running', attempted: [], selectedStep: null });
      schedule(0);
    }

    return {
      /** Begins polling; called once when the store is created. */
      connect(): void {
        stopped = false;
        schedule(0);
      },
      disconnect(): void {
        stopped = true;
        clearTimeout(timer);
      },
      refresh(): void {
        schedule(0);
      },
      /** Arms the loop: it starts whatever is left, from the first unfinished step. */
      start: arm,
      /** The running item finishes; nothing new gets started. */
      stopAfterCurrent(): void {
        patchState(store, { chain: 'idle' });
        notices.push('info', 'Flow stops after the current item.');
      },
      /** Wipes the agent's work (human answers stay) with a new metadata harvest, then runs the whole flow. */
      reharvest(): void {
        patchState(store, { reharvestRequested: true });
        arm();
      },
      /** Documents for the finished tables now, without waiting for the rest. */
      async generateDocuments(): Promise<void> {
        try {
          await firstValueFrom(documentsApi.start());
          notices.push('info', 'Document generation started.');
          schedule(300);
        } catch (error) {
          notices.push(isConflict(error) ? 'warning' : 'danger', apiErrorMessage(error));
        }
      },
      selectStep(step: StepKey | null): void {
        patchState(store, { selectedStep: step === store.activeStep() ? null : step });
      },
      async selectTable(key: string | null): Promise<void> {
        patchState(store, { selectedTable: key, selectedRun: null });
        if (!key) return;
        try {
          await refreshSelectedRun();
        } catch (error) {
          notices.push('danger', apiErrorMessage(error));
        }
      },
    };
  }),
  withHooks({
    onInit(store) {
      const saved = loadChain();
      if (saved) patchState(store, saved);
      effect(() =>
        saveChain({
          chain: store.chain(),
          attempted: store.attempted(),
          reharvestRequested: store.reharvestRequested(),
        }),
      );
      store.connect();
    },
    onDestroy: (store) => store.disconnect(),
  }),
);
