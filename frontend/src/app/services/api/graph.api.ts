import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

import { GraphData } from './graph.models';

/** Tables and edges of the active datasource for the Data map; 409 until the metadata harvest is done. */
@Injectable({ providedIn: 'root' })
export class GraphApi {
  private readonly http = inject(HttpClient);

  graph(): Observable<GraphData> {
    return this.http.get<GraphData>('/api/graph');
  }
}
