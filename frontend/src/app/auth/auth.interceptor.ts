import { HttpErrorResponse, HttpInterceptorFn } from '@angular/common/http';
import { inject } from '@angular/core';
import { catchError, throwError } from 'rxjs';

import { AUTH_API_PREFIX, LOGIN_PATH } from './auth.api';
import { AuthStore } from './auth.store';

/**
 * Adds the bearer token to backend calls (not to the login itself). A 401 from any call but the auth endpoints means
 * the token expired or was refused: the user is logged out. (`/me` failing at startup is handled by `restore()`.)
 */
export const authInterceptor: HttpInterceptorFn = (req, next) => {
  if (!req.url.startsWith('/api/')) return next(req);
  const auth = inject(AuthStore);
  const token = auth.token();
  const request = token && req.url !== LOGIN_PATH
    ? req.clone({ setHeaders: { Authorization: `Bearer ${token}` } })
    : req;
  return next(request).pipe(
    catchError((error: unknown) => {
      if (
        error instanceof HttpErrorResponse && error.status === 401
        && !req.url.startsWith(AUTH_API_PREFIX) && auth.authenticated()
      ) {
        auth.logout('expired');
      }
      return throwError(() => error);
    }),
  );
};
