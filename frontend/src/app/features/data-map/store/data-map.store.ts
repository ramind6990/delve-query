import { computed, inject } from '@angular/core';
import { patchState, signalStore, withComputed, withMethods, withState } from '@ngrx/signals';
import { firstValueFrom } from 'rxjs';

import { apiErrorMessage } from '../../../core/http/api-error';
import { GraphApi, GraphData } from '../../../services/api';
import { demoGraph } from '../graph-demo';
import { buildDataMap } from '../graph-model';

export type MapView = 'tables' | 'groups';

/** What the side panel shows: a table, a link (by its key) or nothing. */
export type MapSelection = { type: 'table'; key: string } | { type: 'link'; key: string } | null;

/** From this many tables on, the map opens on the Groups view. */
export const GROUPS_VIEW_FROM = 80;

interface DataMapState {
  data: GraphData | null;
  loading: boolean;
  error: string;
  view: MapView;
  selection: MapSelection;
  showHubLinks: boolean;
  showUnresolved: boolean;
  /** A group to zoom on after switching to the Tables view. */
  focusGroup: number | null;
}

const initialState: DataMapState = {
  data: null, loading: false, error: '', view: 'tables', selection: null, showHubLinks: true, showUnresolved: false,
  focusGroup: null,
};

/** The Data map page: the graph data, the view, toggles and what is selected. Provided by the page. */
export const DataMapStore = signalStore(
  withState(initialState),
  withComputed((store) => {
    const map = computed(() => {
      const data = store.data();
      return data ? buildDataMap(data) : null;
    });
    return {
      map,
      counts: computed(() => {
        const m = map();
        if (!m) return null;
        const edges = m.links
          .filter((l) => store.showUnresolved() || l.status === 'active')
          .reduce((n, l) => n + l.edges.length, 0);
        return { tables: m.tables.size, groups: m.groups.length, hubs: m.hubs.length, lookups: m.lookups.length, edges };
      }),
      selectedTable: computed(() => {
        const s = store.selection();
        return s?.type === 'table' ? (map()?.tables.get(s.key) ?? null) : null;
      }),
      selectedLink: computed(() => {
        const s = store.selection();
        return s?.type === 'link' ? (map()?.links.find((l) => l.key === s.key) ?? null) : null;
      }),
    };
  }),
  withMethods((store) => {
    const api = inject(GraphApi);
    return {
      /** `demo`: a synthetic schema of that many tables instead of the backend's. */
      async load(demo?: number): Promise<void> {
        patchState(store, { loading: true, error: '' });
        try {
          const data = demo ? demoGraph(demo) : await firstValueFrom(api.graph());
          patchState(store, { data, view: data.tables.length >= GROUPS_VIEW_FROM ? 'groups' : 'tables' });
        } catch (error) {
          patchState(store, { error: apiErrorMessage(error) });
        } finally {
          patchState(store, { loading: false });
        }
      },
      selectTable(key: string | null): void {
        patchState(store, { selection: key ? { type: 'table', key } : null });
      },
      selectLink(key: string): void {
        patchState(store, { selection: { type: 'link', key } });
      },
      /** Finds a table by name: switches to the Tables view and selects it. */
      find(query: string): boolean {
        const q = query.trim().toLowerCase();
        const map = store.map();
        if (!q || !map) return false;
        const keys = [...map.tables.keys()];
        const key = keys.find((k) => k.toLowerCase() === q || k.toLowerCase().endsWith(`.${q}`))
          ?? keys.find((k) => k.toLowerCase().includes(q));
        if (!key) return false;
        patchState(store, { view: 'tables', selection: { type: 'table', key }, focusGroup: null });
        return true;
      },
      setView(view: MapView): void {
        patchState(store, { view, focusGroup: null });
      },
      openGroup(id: number): void {
        patchState(store, { view: 'tables', focusGroup: id, selection: null });
      },
      toggleHubLinks(): void {
        patchState(store, { showHubLinks: !store.showHubLinks() });
      },
      toggleUnresolved(): void {
        patchState(store, { showUnresolved: !store.showUnresolved() });
      },
    };
  }),
);
