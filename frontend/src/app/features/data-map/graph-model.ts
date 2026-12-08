import { UndirectedGraph } from 'graphology';
import louvain from 'graphology-communities-louvain';

import { EdgeKind, EdgeStatus, GraphData, GraphEdge, GraphTable } from '../../services/api';
import { tableKey } from '../../shared/util/table-key';

/** Where a table is drawn: the hub lane, the lookup lane, or inside a group. */
export type Lane = 'hub' | 'lookup' | 'group';

export interface MapTable {
  key: string;
  table: GraphTable;
  /** Distinct other tables with an active edge to this one. */
  refs: number;
  /** Distinct other tables this one is linked with (both directions, active edges). */
  degree: number;
  lane: Lane;
  /** Index into {@link DataMap.groups}; null in the hub and lookup lanes. */
  group: number | null;
  /** External edges of the table (ids of another system): a badge, not a link. */
  external: GraphEdge[];
}

/** All edges from one table to another, drawn as one link. */
export interface MapLink {
  key: string;
  source: string;
  target: string;
  edges: GraphEdge[];
  /** The strongest kind among the edges (declared > inferred > polymorphic > jsonb). */
  kind: EdgeKind;
  /** `active` when any edge is. */
  status: EdgeStatus;
  confidence: number;
  selfLoop: boolean;
  /** The parent sits in a lane. */
  toLane: Lane | null;
  /** Both ends are in groups, different ones. */
  crossGroup: boolean;
}

export interface MapGroup {
  id: number;
  /** "orders · 6 tables". */
  label: string;
  /** Its most connected table, or null for the catch-all groups. */
  anchor: string | null;
  tables: string[];
  kind: 'community' | 'small' | 'unconnected';
}

export interface DataMap {
  tables: Map<string, MapTable>;
  links: MapLink[];
  groups: MapGroup[];
  /** Sorted by refs, most referenced first. */
  hubs: string[];
  lookups: string[];
  /** Tables with at least one active link (the N of the hub threshold). */
  linkedCount: number;
  hubThreshold: number;
}

/** Groups above this size are split again. */
export const MAX_GROUP = 30;
/** Groups up to this size join the group they link to most. */
export const TINY_GROUP = 2;

const KIND_RANK: Record<EdgeKind, number> = { declared: 0, inferred: 1, polymorphic: 2, jsonb: 3, external: 4 };

/** `max(4, ⌈8 % of N⌉)` distinct referencing tables. */
export function hubThreshold(linked: number): number {
  return Math.max(4, Math.ceil(0.08 * linked));
}

/** At most 10 % of the linked tables (at least one) are hubs. */
export function hubCap(linked: number): number {
  return Math.max(1, Math.floor(0.1 * linked));
}

/** A small seeded generator, so the groups come out the same on every visit. */
export function seededRandom(seed: number): () => number {
  let a = seed >>> 0;
  return () => {
    a = (a + 0x6d2b79f5) >>> 0;
    let t = a;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

function parentKey(e: GraphEdge): string | null {
  return e.parentSchemaName && e.parentRelationName ? `${e.parentSchemaName}.${e.parentRelationName}` : null;
}

function buildLinks(data: GraphData, tables: Map<string, MapTable>): MapLink[] {
  const byPair = new Map<string, GraphEdge[]>();
  for (const e of data.edges) {
    const child = tableKey(e);
    const parent = parentKey(e);
    if (!tables.has(child)) continue;
    if (e.kind === 'external' || !parent || !tables.has(parent)) {
      tables.get(child)!.external.push(e);
      continue;
    }
    const pair = `${child}->${parent}`;
    byPair.set(pair, [...(byPair.get(pair) ?? []), e]);
  }
  return [...byPair.entries()].map(([key, edges]) => {
    const [source, target] = key.split('->');
    const kind = edges.map((e) => e.kind).sort((a, b) => KIND_RANK[a] - KIND_RANK[b])[0];
    return {
      key, source, target, edges, kind,
      status: edges.some((e) => e.status === 'active') ? 'active' : 'unresolved',
      confidence: Math.max(...edges.map((e) => e.confidence)),
      selfLoop: source === target,
      toLane: null,
      crossGroup: false,
    } satisfies MapLink;
  });
}

/** Louvain on `keys` (undirected, weighted by the number of edges); a list of communities. */
function communities(keys: string[], links: MapLink[], resolution: number): string[][] {
  const members = new Set(keys);
  const graph = new UndirectedGraph();
  keys.forEach((k) => graph.addNode(k));
  for (const l of links) {
    if (l.status !== 'active' || l.selfLoop || !members.has(l.source) || !members.has(l.target)) continue;
    const weight = l.edges.length;
    if (graph.hasEdge(l.source, l.target)) {
      graph.updateEdgeAttribute(l.source, l.target, 'weight', (w: number | undefined) => (w ?? 0) + weight);
    } else {
      graph.addEdge(l.source, l.target, { weight });
    }
  }
  if (graph.size === 0) return keys.map((k) => [k]);
  const mapping = louvain(graph, { getEdgeWeight: 'weight', resolution, rng: seededRandom(42) });
  const byCommunity = new Map<number, string[]>();
  for (const k of [...keys].sort()) {
    const c = mapping[k];
    byCommunity.set(c, [...(byCommunity.get(c) ?? []), k]);
  }
  return [...byCommunity.values()];
}

/**
 * Lays the tables out logically: links (edges merged per pair), lookups and hubs set apart, the rest in groups.
 * Groups come from active edges only, so showing unresolved edges never reshuffles them.
 */
export function buildDataMap(data: GraphData): DataMap {
  const tables = new Map<string, MapTable>();
  for (const t of data.tables) {
    tables.set(tableKey(t), { key: tableKey(t), table: t, refs: 0, degree: 0, lane: 'group', group: null, external: [] });
  }
  const links = buildLinks(data, tables);

  // refs and degree from active links between different tables
  const referencedBy = new Map<string, Set<string>>();
  const linkedWith = new Map<string, Set<string>>();
  const add = (m: Map<string, Set<string>>, k: string, v: string) => m.set(k, (m.get(k) ?? new Set()).add(v));
  for (const l of links) {
    if (l.status !== 'active' || l.selfLoop) continue;
    add(referencedBy, l.target, l.source);
    add(linkedWith, l.source, l.target);
    add(linkedWith, l.target, l.source);
  }
  for (const t of tables.values()) {
    t.refs = referencedBy.get(t.key)?.size ?? 0;
    t.degree = linkedWith.get(t.key)?.size ?? 0;
  }
  const linkedCount = [...tables.values()].filter((t) => t.degree > 0).length;

  // lookups, then hubs among the others
  const lookups = [...tables.values()]
    .filter((t) => t.table.tableType === 'lookup' && t.refs >= 2)
    .sort((a, b) => b.refs - a.refs || a.key.localeCompare(b.key));
  lookups.forEach((t) => (t.lane = 'lookup'));
  const threshold = hubThreshold(linkedCount);
  const hubs = [...tables.values()]
    .filter((t) => t.lane === 'group' && t.refs >= threshold)
    .sort((a, b) => b.refs - a.refs || a.key.localeCompare(b.key))
    .slice(0, hubCap(linkedCount));
  hubs.forEach((t) => (t.lane = 'hub'));

  const groups = buildGroups([...tables.values()].filter((t) => t.lane === 'group'), links);
  groups.forEach((g) => g.tables.forEach((k) => (tables.get(k)!.group = g.id)));

  for (const l of links) {
    const target = tables.get(l.target)!;
    const source = tables.get(l.source)!;
    l.toLane = target.lane === 'group' ? null : target.lane;
    l.crossGroup = source.group !== null && target.group !== null && source.group !== target.group;
  }

  return {
    tables, links, groups,
    hubs: hubs.map((t) => t.key),
    lookups: lookups.map((t) => t.key),
    linkedCount,
    hubThreshold: threshold,
  };
}

function buildGroups(core: MapTable[], links: MapLink[]): MapGroup[] {
  const coreKeys = new Set(core.map((t) => t.key));
  const neighbours = new Map<string, Map<string, number>>();
  for (const l of links) {
    if (l.status !== 'active' || l.selfLoop || !coreKeys.has(l.source) || !coreKeys.has(l.target)) continue;
    for (const [a, b] of [[l.source, l.target], [l.target, l.source]]) {
      const m = neighbours.get(a) ?? new Map<string, number>();
      m.set(b, (m.get(b) ?? 0) + l.edges.length);
      neighbours.set(a, m);
    }
  }
  const unconnected = core.filter((t) => !neighbours.has(t.key)).map((t) => t.key).sort();
  const connected = core.filter((t) => neighbours.has(t.key)).map((t) => t.key);

  // communities; a too-large one is split once more at a higher resolution
  let parts = communities(connected, links, 1);
  parts = parts.flatMap((p) => (p.length > MAX_GROUP ? communities(p, links, 1.6) : [p]));

  // tiny parts join the part they link to most; tiny parts without outside links go to "small groups"
  const partOf = new Map<string, number>();
  parts.forEach((p, i) => p.forEach((k) => partOf.set(k, i)));
  const small: string[] = [];
  const tinyFirst = parts.map((p, i) => i).filter((i) => parts[i].length <= TINY_GROUP);
  for (const i of tinyFirst) {
    // it may have grown by a merge since
    if (parts[i].length === 0 || parts[i].length > TINY_GROUP) continue;
    const weights = new Map<number, number>();
    for (const k of parts[i]) {
      for (const [n, w] of neighbours.get(k) ?? []) {
        const j = partOf.get(n)!;
        if (j !== i && parts[j].length > 0) weights.set(j, (weights.get(j) ?? 0) + w);
      }
    }
    const best = [...weights.entries()].sort((a, b) => b[1] - a[1] || a[0] - b[0])[0];
    if (best) {
      parts[best[0]].push(...parts[i]);
      parts[i].forEach((k) => partOf.set(k, best[0]));
    } else {
      small.push(...parts[i]);
    }
    parts[i] = [];
  }

  const anchorOf = (keys: string[]): string => {
    const score = (k: string) => [...(neighbours.get(k)?.values() ?? [])].reduce((s, w) => s + w, 0);
    return [...keys].sort((a, b) => score(b) - score(a) || a.localeCompare(b))[0];
  };
  const name = (k: string) => k.slice(k.indexOf('.') + 1);
  const plural = (n: number) => `${n} table${n === 1 ? '' : 's'}`;

  const groups: Omit<MapGroup, 'id'>[] = parts
    .filter((p) => p.length > 0)
    .map((p) => {
      const anchor = anchorOf(p);
      return { label: `${name(anchor)} · ${plural(p.length)}`, anchor, tables: [...p].sort(), kind: 'community' as const };
    })
    .sort((a, b) => b.tables.length - a.tables.length || a.label.localeCompare(b.label));
  if (small.length) {
    groups.push({ label: `Small clusters · ${plural(small.length)}`, anchor: null, tables: small.sort(), kind: 'small' });
  }
  if (unconnected.length) {
    groups.push({ label: `Unconnected · ${plural(unconnected.length)}`, anchor: null, tables: unconnected, kind: 'unconnected' });
  }
  return groups.map((g, id) => ({ ...g, id }));
}

/** One node per group (plus the hubs), links counted between them: the Groups view. */
export interface GroupLink {
  key: string;
  source: string;
  target: string;
  count: number;
}

/** Node ids of the Groups view: `group:<id>` or a hub's table key. */
export function groupNodeId(map: DataMap, tableKeyValue: string): string | null {
  const t = map.tables.get(tableKeyValue);
  if (!t || t.lane === 'lookup') return null;
  return t.lane === 'hub' ? t.key : `group:${t.group}`;
}

export function groupLinks(map: DataMap, includeUnresolved: boolean): GroupLink[] {
  const counts = new Map<string, number>();
  for (const l of map.links) {
    if (l.selfLoop || (!includeUnresolved && l.status !== 'active')) continue;
    const a = groupNodeId(map, l.source);
    const b = groupNodeId(map, l.target);
    if (!a || !b || a === b) continue;
    const key = `${a}->${b}`;
    counts.set(key, (counts.get(key) ?? 0) + l.edges.length);
  }
  return [...counts.entries()].map(([key, count]) => {
    const [source, target] = key.split('->');
    return { key, source, target, count };
  });
}
