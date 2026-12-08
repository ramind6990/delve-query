import { GraphData, GraphEdge, GraphTable } from '../../services/api';
import { seededRandom } from './graph-model';

const DOMAINS = ['order', 'invoice', 'ticket', 'product', 'shipment', 'campaign', 'contract', 'asset', 'project',
  'employee', 'payment', 'review', 'warehouse', 'course', 'claim', 'device', 'booking', 'listing', 'survey', 'report'];
const SUFFIXES = ['s', '_items', '_events', '_notes', '_lines', '_history', '_tags', '_links', '_files', '_status_log',
  '_versions', '_comments', '_approvals', '_metrics'];

/**
 * A synthetic schema of about `n` tables for checking the map at scale (`/data-map?demo=200`) and in the specs: two
 * hubs (users, customers), three lookups, domains of 5–14 tables with tree-shaped FKs, a few links across domains,
 * and some tables with no edge.
 */
export function demoGraph(n: number, seed = 7): GraphData {
  const rnd = seededRandom(seed);
  const tables: GraphTable[] = [];
  const edges: GraphEdge[] = [];
  const table = (name: string, tableType: string | null = null): string => {
    tables.push({
      schemaName: 'public', relationName: name, kind: 'table', columns: 4 + Math.floor(rnd() * 20),
      rows: Math.floor(rnd() * 1_000_000), tableType, description: null,
    });
    return name;
  };
  const edge = (child: string, parent: string, kind: GraphEdge['kind'] = 'declared'): void => {
    edges.push({
      id: edges.length + 1, schemaName: 'public', relationName: child, childColumns: [`${parent}_id`],
      parentSchemaName: 'public', parentRelationName: parent, parentColumns: ['id'], kind, status: 'active',
      cardinality: 'many_to_one', confidence: kind === 'declared' ? 1 : 0.85, note: null,
    });
  };

  const hubs = [table('users'), table('customers')];
  const lookups = [table('countries', 'lookup'), table('currencies', 'lookup'), table('statuses', 'lookup')];
  const isolated = Math.max(1, Math.round(n * 0.05));
  const domainRoots: string[] = [];
  let d = 0;
  while (tables.length < n - isolated) {
    const domain = `${DOMAINS[d % DOMAINS.length]}${d >= DOMAINS.length ? Math.floor(d / DOMAINS.length) + 1 : ''}`;
    const size = Math.min(5 + Math.floor(rnd() * 10), n - isolated - tables.length);
    const members: string[] = [];
    for (let i = 0; i < size; i++) {
      const name = table(`${domain}${SUFFIXES[i % SUFFIXES.length]}${i >= SUFFIXES.length ? i : ''}`);
      if (members.length) edge(name, members[Math.floor(rnd() * members.length)], rnd() < 0.2 ? 'inferred' : 'declared');
      members.push(name);
    }
    edge(members[0], hubs[Math.floor(rnd() * hubs.length)]);
    if (rnd() < 0.6) edge(members[Math.min(1, members.length - 1)], hubs[0]);
    if (rnd() < 0.5) edge(members[0], lookups[Math.floor(rnd() * lookups.length)]);
    if (domainRoots.length && rnd() < 0.4) edge(members[members.length - 1], domainRoots[Math.floor(rnd() * domainRoots.length)], 'inferred');
    domainRoots.push(members[0]);
    d++;
  }
  while (tables.length < n) table(`staging_${tables.length}`, 'staging');
  return { datasource: 'demo', tables, edges };
}
