import { HttpErrorResponse } from '@angular/common/http';
import { computed, inject } from '@angular/core';
import { patchState, signalStore, withComputed, withMethods, withState } from '@ngrx/signals';
import { firstValueFrom } from 'rxjs';

import { apiErrorMessage, isConflict } from '../../../core/http/api-error';
import { NoticeStore } from '../../../core/notices/notice.store';
import { AnswerInput, AnswerProblems, Question, QuestionsApi } from '../../../services/api';
import { tableKey } from '../../../shared/util/table-key';
import { FlowStore } from '../../harvest-flow/store/flow.store';
import {
  Draft,
  draftProblem,
  fromStoredAnswer,
  isDraftComplete,
  isEditable,
  toAnswerInput,
  toDismissInput,
} from './drafts';

/** A table with questions, as the sidebar lists it. */
export interface QuestionTable {
  key: string;
  schemaName: string;
  relationName: string;
  total: number;
  open: number;
  /** Answered or dismissed, not used by a resolve run yet. */
  answered: number;
  resolved: number;
}

interface QuestionsState {
  questions: Question[];
  selectedTable: string | null;
  expanded: number[];
  drafts: Record<number, Draft>;
  errors: Partial<Record<number, string[]>>;
  /** Shown under the table header: why "Send all answers" did not send. */
  tableError: string | null;
  saving: boolean;
  loaded: boolean;
  failed: string | null;
}

const initialState: QuestionsState = {
  questions: [],
  selectedTable: null,
  expanded: [],
  drafts: {},
  errors: {},
  tableError: null,
  saving: false,
  loaded: false,
  failed: null,
};

function groupTables(questions: Question[]): QuestionTable[] {
  const byKey = new Map<string, QuestionTable>();
  for (const q of questions) {
    const key = tableKey(q);
    const t = byKey.get(key) ?? {
      key, schemaName: q.schemaName, relationName: q.relationName, total: 0, open: 0, answered: 0, resolved: 0,
    };
    t.total++;
    if (q.status === 'open') t.open++;
    else if (q.status === 'answered' || q.status === 'dismissed') t.answered++;
    else if (q.status === 'resolved') t.resolved++;
    byKey.set(key, t);
  }
  return [...byKey.values()].sort((a, b) => (b.open > 0 ? 1 : 0) - (a.open > 0 ? 1 : 0) || a.key.localeCompare(b.key));
}

/** The problems of a refused answer request, by question id. */
function problemsOf(error: unknown): AnswerProblems | null {
  if (!(error instanceof HttpErrorResponse) || error.status !== 400) return null;
  const body: unknown = error.error;
  return body && typeof body === 'object' ? (body as AnswerProblems) : null;
}

/**
 * The Questions page: escalated questions grouped by table, drafts of answers, and sending them, one question or a
 * whole table at a time. After answering, the harvest flow refreshes at once: a table whose last open question was
 * answered becomes `ready`, and an armed flow resolves it.
 */
export const QuestionsStore = signalStore(
  withState(initialState),
  withComputed((store) => {
    const visible = computed(() => store.questions().filter((q) => q.status !== 'stale'));
    const tables = computed(() => groupTables(visible()));
    const selectedQuestions = computed(() => visible().filter((q) => tableKey(q) === store.selectedTable()));
    const selectedOpen = computed(() => selectedQuestions().filter((q) => q.status === 'open'));
    return {
      tables,
      selected: computed(() => tables().find((t) => t.key === store.selectedTable()) ?? null),
      selectedQuestions,
      selectedOpen,
      /** Open questions of the selected table with a complete draft. */
      selectedDrafted: computed(() => selectedOpen().filter((q) => isDraftComplete(q, store.drafts()[q.id])).length),
      openTotal: computed(() => visible().filter((q) => q.status === 'open').length),
    };
  }),
  withMethods((store) => {
    const api = inject(QuestionsApi);
    const flow = inject(FlowStore);
    const notices = inject(NoticeStore);

    /** Keeps the admin's drafts; questions answered elsewhere get their stored answer as the draft. */
    function mergeDrafts(questions: Question[], keepTyped: boolean): Record<number, Draft> {
      const out: Record<number, Draft> = {};
      for (const q of questions) {
        if (!isEditable(q.status)) continue;
        const typed = keepTyped ? store.drafts()[q.id] : undefined;
        out[q.id] = typed ?? fromStoredAnswer(q);
      }
      return out;
    }

    async function load(keepTyped = true): Promise<void> {
      try {
        const questions = await firstValueFrom(api.list());
        const keys = new Set(questions.filter((q) => q.status !== 'stale').map(tableKey));
        const current = store.selectedTable();
        const selectedTable = current && keys.has(current) ? current : (groupTables(questions)[0]?.key ?? null);
        patchState(store, {
          questions, selectedTable, drafts: mergeDrafts(questions, keepTyped), loaded: true, failed: null,
        });
      } catch (error) {
        patchState(store, { loaded: true, failed: apiErrorMessage(error) });
      }
    }

    function setErrors(ids: number[], errors: Record<number, string[]>): void {
      const next = { ...store.errors() };
      for (const id of ids) delete next[id];
      patchState(store, { errors: { ...next, ...errors } });
    }

    function expand(ids: number[]): void {
      patchState(store, { expanded: [...new Set([...store.expanded(), ...ids])] });
    }

    /** Sends the answers in one request (all or nothing). Returns true when they were stored. */
    async function send(answers: AnswerInput[]): Promise<boolean> {
      const ids = answers.map((a) => a.questionId);
      patchState(store, { saving: true });
      try {
        const result = await firstValueFrom(api.answer(answers));
        setErrors(ids, {});
        patchState(store, { expanded: store.expanded().filter((id) => !ids.includes(id)) });
        const drafts = { ...store.drafts() };
        for (const id of ids) delete drafts[id];
        patchState(store, { drafts });
        await load();
        flow.refresh();
        const ready = result.tables.filter((t) => t.status === 'ready').map(tableKey);
        notices.push('success', ready.length
          ? `Saved. ${ready.join(', ')} ${ready.length > 1 ? 'are' : 'is'} ready to resolve.`
          : `Saved ${answers.length} answer${answers.length > 1 ? 's' : ''}.`);
        return true;
      } catch (error) {
        const problems = problemsOf(error);
        if (problems) {
          const byId: Record<number, string[]> = {};
          for (const [id, list] of Object.entries(problems)) {
            if (Number(id) > 0) byId[Number(id)] = list;
          }
          setErrors(ids, byId);
          expand(Object.keys(byId).map(Number));
          notices.push('danger', 'Some answers were refused; nothing was saved.');
        } else {
          notices.push(isConflict(error) ? 'warning' : 'danger', apiErrorMessage(error));
        }
        return false;
      } finally {
        patchState(store, { saving: false });
      }
    }

    function byId(id: number): Question | undefined {
      return store.questions().find((q) => q.id === id);
    }

    return {
      load,
      select(key: string | null): void {
        if (key && key !== store.selectedTable()) patchState(store, { selectedTable: key, tableError: null });
      },
      toggle(id: number): void {
        const expanded = store.expanded();
        patchState(store, { expanded: expanded.includes(id) ? expanded.filter((x) => x !== id) : [...expanded, id] });
      },
      setDraft(id: number, patch: Partial<Draft>): void {
        patchState(store, { drafts: { ...store.drafts(), [id]: { ...store.drafts()[id], ...patch } }, tableError: null });
        if (store.errors()[id]) setErrors([id], {});
      },
      /** Saves one question's draft, or shows why it cannot be sent. */
      async save(id: number): Promise<void> {
        const q = byId(id);
        if (!q) return;
        const draft = store.drafts()[id];
        const problem = draftProblem(q, draft);
        if (problem) {
          setErrors([id], { [id]: [problem] });
          return;
        }
        await send([toAnswerInput(q, draft!)]);
      },
      /** "I don't know". */
      async dismiss(id: number): Promise<void> {
        const q = byId(id);
        if (q) await send([toDismissInput(q, store.drafts()[id])]);
      },
      /** Every open question of the selected table at once; only when each has a complete draft. */
      async sendTable(): Promise<void> {
        const open = store.selectedOpen();
        const missing = open.filter((q) => !isDraftComplete(q, store.drafts()[q.id]));
        if (missing.length) {
          const errors: Record<number, string[]> = {};
          for (const q of missing) errors[q.id] = [draftProblem(q, store.drafts()[q.id])!];
          setErrors(missing.map((q) => q.id), errors);
          expand(missing.map((q) => q.id));
          patchState(store, {
            tableError: `Answer every open question of this table first (${missing.length} left).`,
          });
          return;
        }
        patchState(store, { tableError: null });
        await send(open.map((q) => toAnswerInput(q, store.drafts()[q.id])));
      },
    };
  }),
);
