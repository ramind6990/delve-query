import { GraphData, GraphEdge, GraphTable } from '../../services/api';
import { demoGraph } from './graph-demo';
import { MAX_GROUP, buildDataMap, groupLinks, hubCap, hubThreshold } from './graph-model';

function t(name: string, tableType: string | null = null): GraphTable {
  return { schemaName: 'public', relationName: name, kind: 'table', columns: 3, rows: 10, tableType, description: null };
}

let nextId = 1;
function e(child: string, parent: string | null, extra: Partial<GraphEdge> = {}): GraphEdge {
  return {
    id: nextId++, schemaName: 'public', relationName: child, childColumns: [`${parent ?? 'x'}_id`],
    parentSchemaName: parent ? 'public' : null, parentRelationName: parent, parentColumns: parent ? ['id'] : null,
    kind: parent ? 'declared' : 'external', status: 'active', cardinality: 'many_to_one', confidence: 1, note: null,
    ...extra,
  };
}

function data(tables: GraphTable[], edges: GraphEdge[]): GraphData {
  return { datasource: 'test', tables, edges };
}

/** A star: `hub` referenced by `n` children that are otherwise in pairs. */
function star(n: number): GraphData {
  const tables = [t('hub')];
  const edges: GraphEdge[] = [];
  for (let i = 0; i < n; i++) {
    tables.push(t(`c${i}`));
    edges.push(e(`c${i}`, 'hub'));
  }
  return data(tables, edges);
}

describe('hub threshold', () => {
  it('needs at least 4 referencing tables, 8 % on big schemas', () => {
    expect(hubThreshold(5)).toBe(4);
    expect(hubThreshold(50)).toBe(4);
    expect(hubThreshold(200)).toBe(16);
    expect(hubCap(5)).toBe(1);
    expect(hubCap(200)).toBe(20);
  });

  it('finds no hub on a small schema', () => {
    const map = buildDataMap(star(3));
    expect(map.hubs).toEqual([]);
    expect(map.groups).toHaveLength(1);
  });

  it('sets a table referenced by many apart', () => {
    const map = buildDataMap(star(8));
    expect(map.hubs).toEqual(['public.hub']);
    expect(map.tables.get('public.hub')!.refs).toBe(8);
    expect(map.tables.get('public.hub')!.lane).toBe('hub');
    // the children only had the hub in common
    expect(map.groups.map((g) => g.kind)).toEqual(['unconnected']);
    expect(map.links.every((l) => l.toLane === 'hub')).toBe(true);
  });

  it('keeps at most 10 % of the linked tables as hubs, the most referenced first', () => {
    const tables = [t('a'), t('b'), t('c')];
    const edges: GraphEdge[] = [];
    for (let i = 0; i < 20; i++) {
      tables.push(t(`x${i}`));
      edges.push(e(`x${i}`, 'a'));
      if (i < 12) edges.push(e(`x${i}`, 'b'));
      if (i < 6) edges.push(e(`x${i}`, 'c'));
    }
    const map = buildDataMap(data(tables, edges));
    expect(map.linkedCount).toBe(23);
    expect(map.hubs).toEqual(['public.a', 'public.b']);
  });
});

describe('lookups', () => {
  it('puts lookup tables referenced twice or more in their own lane', () => {
    const map = buildDataMap(data(
      [t('countries', 'lookup'), t('currencies', 'lookup'), t('a'), t('b')],
      [e('a', 'countries'), e('b', 'countries'), e('a', 'currencies'), e('a', 'b')],
    ));
    expect(map.lookups).toEqual(['public.countries']);
    expect(map.tables.get('public.currencies')!.lane).toBe('group');
    expect(map.links.find((l) => l.target === 'public.countries')!.toLane).toBe('lookup');
  });
});

describe('links', () => {
  it('merges edges of one pair, loops self-references and badges external edges', () => {
    const map = buildDataMap(data([t('a'), t('b')], [
      e('a', 'b'), e('a', 'b', { kind: 'inferred', confidence: 0.6 }), e('b', 'b'), e('a', null),
    ]));
    const ab = map.links.find((l) => l.key === 'public.a->public.b')!;
    expect(ab.edges).toHaveLength(2);
    expect(ab.kind).toBe('declared');
    expect(map.links.find((l) => l.selfLoop)!.source).toBe('public.b');
    expect(map.tables.get('public.b')!.refs).toBe(1);
    expect(map.tables.get('public.a')!.external).toHaveLength(1);
  });

  it('groups from active edges only', () => {
    const map = buildDataMap(data([t('a'), t('b')], [e('a', 'b', { status: 'unresolved' })]));
    expect(map.groups.map((g) => g.kind)).toEqual(['unconnected']);
    expect(map.links[0].status).toBe('unresolved');
  });
});

describe('groups', () => {
  it('splits two separate areas and names each after its most connected table', () => {
    const map = buildDataMap(data(
      [t('orders'), t('order_items'), t('payments'), t('tickets'), t('ticket_messages'), t('ticket_tags'), t('lonely')],
      [e('order_items', 'orders'), e('payments', 'orders'), e('ticket_messages', 'tickets'), e('ticket_tags', 'tickets')],
    ));
    expect(map.groups.map((g) => g.label)).toEqual(['orders · 3 tables', 'tickets · 3 tables', 'Unconnected · 1 table']);
    expect(map.tables.get('public.lonely')!.group).toBe(2);
  });

  it('merges a pair into the group it links to', () => {
    const tables = ['a', 'b', 'c', 'd', 'p', 'q'].map((n) => t(n));
    const map = buildDataMap(data(tables, [
      e('b', 'a'), e('c', 'a'), e('d', 'a'), e('c', 'b'), e('d', 'c'), e('q', 'p'), e('p', 'a'),
    ]));
    expect(map.groups.filter((g) => g.kind === 'community').every((g) => g.tables.length > 2)).toBe(true);
  });

  it('collects isolated pairs as small clusters', () => {
    const map = buildDataMap(data([t('a'), t('b'), t('c'), t('d')], [e('a', 'b'), e('c', 'd')]));
    expect(map.groups.map((g) => g.label)).toEqual(['Small clusters · 4 tables']);
  });

  it('stays readable and stable at 200 tables', () => {
    const graph = demoGraph(200);
    const first = buildDataMap(graph);
    const again = buildDataMap(graph);
    expect(first.tables.size).toBe(200);
    expect(first.hubs).toContain('public.users');
    expect(first.lookups.length).toBeGreaterThan(0);
    expect(first.groups.length).toBeGreaterThan(5);
    expect(Math.max(...first.groups.filter((g) => g.kind === 'community').map((g) => g.tables.length)))
      .toBeLessThanOrEqual(MAX_GROUP);
    expect(again.groups.map((g) => g.tables)).toEqual(first.groups.map((g) => g.tables));
    const placed = [...first.tables.values()].filter((x) => x.lane !== 'group' || x.group !== null);
    expect(placed).toHaveLength(200);
  });

  it('counts links between groups and hubs for the Groups view', () => {
    const map = buildDataMap(demoGraph(60));
    const links = groupLinks(map, false);
    expect(links.length).toBeGreaterThan(0);
    expect(links.every((l) => l.source !== l.target && l.count > 0)).toBe(true);
  });
});
