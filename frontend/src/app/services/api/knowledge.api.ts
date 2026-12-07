import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

import { EvidenceDetail, EvidenceItem, KnowledgeTable, TableFacts } from './knowledge.models';

/** Facts and evidence the harvest stored for the active datasource (read-only). */
@Injectable({ providedIn: 'root' })
export class KnowledgeApi {
  private readonly http = inject(HttpClient);

  tables(): Observable<KnowledgeTable[]> {
    return this.http.get<KnowledgeTable[]>('/api/knowledge/tables');
  }

  facts(schema: string, relation: string): Observable<TableFacts> {
    return this.http.get<TableFacts>(`${KnowledgeApi.table(schema, relation)}/facts`);
  }

  evidence(schema: string, relation: string): Observable<EvidenceItem[]> {
    return this.http.get<EvidenceItem[]>(`${KnowledgeApi.table(schema, relation)}/evidence`);
  }

  evidenceDetail(id: number): Observable<EvidenceDetail> {
    return this.http.get<EvidenceDetail>(`/api/knowledge/evidence/${id}`);
  }

  private static table(schema: string, relation: string): string {
    return `/api/knowledge/tables/${encodeURIComponent(schema)}/${encodeURIComponent(relation)}`;
  }
}
