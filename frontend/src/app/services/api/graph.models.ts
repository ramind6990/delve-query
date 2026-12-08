/** A table of the Data map (`GET /api/graph`); the facts are null until the harvest knows them. */
export interface GraphTable {
  schemaName: string;
  relationName: string;
  kind: 'table' | 'partitioned_table';
  columns: number;
  rows: number | null;
  /** The agent's `table_type` (`lookup`, `event_log`, …). */
  tableType: string | null;
  description: string | null;
}

export type EdgeKind = 'declared' | 'inferred' | 'polymorphic' | 'jsonb' | 'external';
export type EdgeStatus = 'active' | 'unresolved';

/** An edge child → parent; the parent fields are null for an `external` edge. */
export interface GraphEdge {
  id: number;
  schemaName: string;
  relationName: string;
  childColumns: string[];
  parentSchemaName: string | null;
  parentRelationName: string | null;
  parentColumns: string[] | null;
  kind: EdgeKind;
  status: EdgeStatus;
  cardinality: 'many_to_one' | 'one_to_one' | null;
  confidence: number;
  note: string | null;
}

export interface GraphData {
  datasource: string;
  tables: GraphTable[];
  edges: GraphEdge[];
}
