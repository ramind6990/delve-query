import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

import { LoginResponse, Me } from './auth.models';

export const AUTH_API_PREFIX = '/api/auth/';
export const LOGIN_PATH = '/api/auth/login';

@Injectable({ providedIn: 'root' })
export class AuthApi {
  private readonly http = inject(HttpClient);

  /** 401 with "Wrong username or password." when they do not match. */
  login(username: string, password: string): Observable<LoginResponse> {
    return this.http.post<LoginResponse>(LOGIN_PATH, { username, password });
  }

  me(): Observable<Me> {
    return this.http.get<Me>(`${AUTH_API_PREFIX}me`);
  }
}
