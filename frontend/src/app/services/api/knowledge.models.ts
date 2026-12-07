/** `review`: needs a human look; `pending`: the agent asked a question, the value holds its id. */
export type FactStatus = 'active' | 'rejected' | 'review' | 'pending';

/** A catalog table with how much the harvest knows about it. */
export interface KnowledgeTable {
  schemaName: string;
  relationName: string;
  kind: string;
  factCount: number;
  evidenceCount: number;
  reviewCount: number;
  pendingCount: number;
}

export interface KnowledgeColumn {
  name: string;
  dataType: string;
  position: number;
}

/** A fact; `value` is its stored JSON. `columnName` null: about the table. */
export interface Fact {
  id: number;
  columnName: string | null;
  field: string;
  value: unknown;
  confidence: number;
  status: FactStatus;
  stage: string;
  evidenceIds: number[];
  writtenAt: string;
}

export interface TableFacts {
  columns: KnowledgeColumn[];
  facts: Fact[];
}

/** An evidence row in a list, summarized. `own`: about this table (else cited by its facts or edges). */
export interface EvidenceItem {
  id: number;
  schemaName: string | null;
  relationName: string | null;
  columnName: string | null;
  type: string;
  source: string;
  stage: string;
  summary: string;
  measuredAt: string;
  own: boolean;
}

export interface CitingFact {
  id: number;
  schemaName: string | null;
  relationName: string | null;
  columnName: string | null;
  field: string;
  value: unknown;
  status: FactStatus;
}

export interface CitingEdge {
  id: number;
  schemaName: string;
  relationName: string;
  childColumns: string[];
  parentSchemaName: string | null;
  parentRelationName: string | null;
  parentColumns: string[] | null;
  kind: string;
  status: string;
}

/** One evidence row in full, with what cites it. `sourceRank`: lower wins. */
export interface EvidenceDetail extends Omit<EvidenceItem, 'own'> {
  sourceRank: number;
  result: unknown;
  citedByFacts: CitingFact[];
  citedByEdges: CitingEdge[];
}
