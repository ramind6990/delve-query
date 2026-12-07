import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

import { AgentRunStarted, BatchStep, BatchTable, RunMode, RunView } from './agent.models';

/** Table agent runs and the batch flow's table rows. */
@Injectable({ providedIn: 'root' })
export class AgentApi {
  private readonly http = inject(HttpClient);

  /** Tables in run order (parents first). `labeling`: all; `resolution`: tables with questions. */
  tables(step: BatchStep): Observable<BatchTable[]> {
    return this.http.get<BatchTable[]>('/api/agent/tables', { params: { step } });
  }

  start(schema: string, relation: string, mode: RunMode): Observable<AgentRunStarted> {
    const path = `/api/agent/tables/${encodeURIComponent(schema)}/${encodeURIComponent(relation)}/run`;
    return this.http.post<AgentRunStarted>(path, null, { params: { mode } });
  }

  run(id: number): Observable<RunView> {
    return this.http.get<RunView>(`/api/agent/runs/${id}`);
  }

  /** Latest first. */
  runs(filter: { schema?: string; relation?: string; limit?: number } = {}): Observable<RunView[]> {
    let params = new HttpParams();
    if (filter.schema) params = params.set('schema', filter.schema);
    if (filter.relation) params = params.set('relation', filter.relation);
    if (filter.limit) params = params.set('limit', filter.limit);
    return this.http.get<RunView[]>('/api/agent/runs', { params });
  }
}
