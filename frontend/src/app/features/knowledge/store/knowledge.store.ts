import { computed, inject } from '@angular/core';
import { patchState, signalStore, withComputed, withMethods, withState } from '@ngrx/signals';
import { firstValueFrom } from 'rxjs';

import { apiErrorMessage } from '../../../core/http/api-error';
import {
  EvidenceDetail,
  EvidenceItem,
  Fact,
  FactStatus,
  KnowledgeApi,
  KnowledgeColumn,
  KnowledgeTable,
  TableFacts,
} from '../../../services/api';
import { tableKey } from '../../../shared/util/table-key';

export type KnowledgeTab = 'facts' | 'evidence';
/** `all`, `table` (table-level only) or a column name. */
export type SubjectFilter = string;
export type StatusFilter = 'all' | FactStatus;

/** Facts of one subject: the table (`column` null) or one column. */
export interface FactGroup {
  key: string;
  column: KnowledgeColumn | null;
  facts: Fact[];
}

interface KnowledgeState {
  tables: KnowledgeTable[];
  filter: string;
  selectedTable: string | null;
  tab: KnowledgeTab;
  subject: SubjectFilter;
  status: StatusFilter;
  facts: TableFacts | null;
  evidence: EvidenceItem[] | null;
  tableLoading: boolean;
  tableError: string | null;
  /** The evidence open in the modal. */
  detailId: number | null;
  detail: EvidenceDetail | null;
  detailError: string | null;
  loaded: boolean;
  failed: string | null;
}

const initialState: KnowledgeState = {
  tables: [],
  filter: '',
  selectedTable: null,
  tab: 'facts',
  subject: 'all',
  status: 'all',
  facts: null,
  evidence: null,
  tableLoading: false,
  tableError: null,
  detailId: null,
  detail: null,
  detailError: null,
  loaded: false,
  failed: null,
};

const TABLE = 'table';

function matchesSubject(subject: SubjectFilter, column: string | null): boolean {
  return subject === 'all' || (subject === TABLE ? column === null : column === subject);
}

/** The Knowledge page: tables of the catalog, the picked table's facts and evidence, and one evidence row in full. */
export const KnowledgeStore = signalStore(
  withState(initialState),
  withComputed((store) => {
    const known = computed(() => store.tables().filter((t) => t.factCount > 0 || t.evidenceCount > 0));
    const selected = computed(() => known().find((t) => tableKey(t) === store.selectedTable()) ?? null);
    const groups = computed<FactGroup[]>(() => {
      const data = store.facts();
      if (!data) return [];
      const facts = data.facts.filter((f) =>
        matchesSubject(store.subject(), f.columnName) && (store.status() === 'all' || f.status === store.status()));
      const byColumn = new Map<string | null, Fact[]>();
      for (const f of facts) byColumn.set(f.columnName, [...(byColumn.get(f.columnName) ?? []), f]);
      const out: FactGroup[] = [];
      if (byColumn.has(null)) out.push({ key: '', column: null, facts: byColumn.get(null)! });
      for (const c of data.columns) {
        const list = byColumn.get(c.name);
        if (list) out.push({ key: c.name, column: c, facts: list });
      }
      return out;
    });
    return {
      known,
      visibleTables: computed(() => {
        const q = store.filter().trim().toLowerCase();
        return q ? known().filter((t) => tableKey(t).toLowerCase().includes(q)) : known();
      }),
      selected,
      groups,
      shownFacts: computed(() => groups().reduce((n, g) => n + g.facts.length, 0)),
      shownEvidence: computed(() =>
        (store.evidence() ?? []).filter((e) => matchesSubject(store.subject(), e.own ? e.columnName : '\u0000'))),
      /** Table-level facts by field, for the header line. */
      tableFacts: computed(() => {
        const out: Record<string, Fact> = {};
        for (const f of store.facts()?.facts ?? []) if (f.columnName === null) out[f.field] = f;
        return out;
      }),
      totals: computed(() => known().reduce(
        (s, t) => ({ facts: s.facts + t.factCount, evidence: s.evidence + t.evidenceCount }), { facts: 0, evidence: 0 })),
    };
  }),
  withMethods((store) => {
    const api = inject(KnowledgeApi);

    function split(key: string): [string, string] {
      const dot = key.indexOf('.');
      return [key.slice(0, dot), key.slice(dot + 1)];
    }

    async function loadFacts(key: string): Promise<void> {
      const [schema, relation] = split(key);
      patchState(store, { tableLoading: true, tableError: null });
      try {
        const facts = await firstValueFrom(api.facts(schema, relation));
        if (store.selectedTable() === key) patchState(store, { facts });
      } catch (error) {
        if (store.selectedTable() === key) patchState(store, { tableError: apiErrorMessage(error) });
      } finally {
        if (store.selectedTable() === key) patchState(store, { tableLoading: false });
      }
    }

    async function loadEvidence(key: string): Promise<void> {
      const [schema, relation] = split(key);
      try {
        const evidence = await firstValueFrom(api.evidence(schema, relation));
        if (store.selectedTable() === key) patchState(store, { evidence });
      } catch (error) {
        if (store.selectedTable() === key) patchState(store, { tableError: apiErrorMessage(error) });
      }
    }

    function select(key: string | null): void {
      if (!key || key === store.selectedTable()) return;
      patchState(store, { selectedTable: key, facts: null, evidence: null, subject: 'all', tableError: null });
      void loadFacts(key);
      if (store.tab() === 'evidence') void loadEvidence(key);
    }

    return {
      select,
      async load(preferred?: string): Promise<void> {
        try {
          const tables = await firstValueFrom(api.tables());
          patchState(store, { tables, loaded: true, failed: null });
          const keys = store.known().map(tableKey);
          const pick = [preferred, store.selectedTable()].find((k) => k && keys.includes(k)) ?? keys[0] ?? null;
          select(pick);
        } catch (error) {
          patchState(store, { loaded: true, failed: apiErrorMessage(error) });
        }
      },
      setFilter(filter: string): void {
        patchState(store, { filter });
      },
      setTab(tab: KnowledgeTab): void {
        patchState(store, { tab });
        const key = store.selectedTable();
        if (tab === 'evidence' && key && !store.evidence()) void loadEvidence(key);
      },
      setSubject(subject: SubjectFilter): void {
        patchState(store, { subject });
      },
      setStatus(status: StatusFilter): void {
        patchState(store, { status });
      },
      async openEvidence(id: number): Promise<void> {
        patchState(store, { detailId: id, detail: null, detailError: null });
        try {
          const detail = await firstValueFrom(api.evidenceDetail(id));
          if (store.detailId() === id) patchState(store, { detail });
        } catch (error) {
          if (store.detailId() === id) patchState(store, { detailError: apiErrorMessage(error) });
        }
      },
      closeEvidence(): void {
        patchState(store, { detailId: null, detail: null, detailError: null });
      },
    };
  }),
);
