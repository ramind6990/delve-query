import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

import { HarvestRun, HarvestStarted } from './harvest.models';

/** Metadata harvest of the active datasource. Starting one wipes everything except human answers. */
@Injectable({ providedIn: 'root' })
export class HarvestApi {
  private readonly http = inject(HttpClient);

  start(): Observable<HarvestStarted> {
    return this.http.post<HarvestStarted>('/api/harvest', null);
  }

  latest(): Observable<HarvestRun> {
    return this.http.get<HarvestRun>('/api/harvest/runs/latest');
  }

  run(id: number): Observable<HarvestRun> {
    return this.http.get<HarvestRun>(`/api/harvest/runs/${id}`);
  }
}
