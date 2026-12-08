import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

import { ChatDatasource } from './chat.models';

/** The chat's REST side; the conversation itself goes over the WebSocket. */
@Injectable({ providedIn: 'root' })
export class ChatApi {
  private readonly http = inject(HttpClient);

  /** Datasources with a finished harvest, sorted; empty when none is harvested yet. */
  datasources(): Observable<ChatDatasource[]> {
    return this.http.get<ChatDatasource[]>('/api/chat/datasources');
  }
}
