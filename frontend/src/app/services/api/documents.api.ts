import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

import { DocumentRun, DocumentRunStarted } from './documents.models';

/** Document Generation: table cards and embeddings for the finished tables. */
@Injectable({ providedIn: 'root' })
export class DocumentsApi {
  private readonly http = inject(HttpClient);

  start(): Observable<DocumentRunStarted> {
    return this.http.post<DocumentRunStarted>('/api/documents', null);
  }

  latest(): Observable<DocumentRun> {
    return this.http.get<DocumentRun>('/api/documents/runs/latest');
  }

  run(id: number): Observable<DocumentRun> {
    return this.http.get<DocumentRun>(`/api/documents/runs/${id}`);
  }
}
