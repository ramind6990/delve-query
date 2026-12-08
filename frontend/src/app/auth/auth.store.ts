import { InjectionToken, computed, inject } from '@angular/core';
import { patchState, signalStore, withComputed, withMethods, withState } from '@ngrx/signals';
import { firstValueFrom } from 'rxjs';

import { AuthApi } from './auth.api';
import { LogoutReason, Me, Role } from './auth.models';
import { clearToken, readToken, writeToken } from './token.storage';

/** Leaves the app for a URL with a full page load; replaced in tests. */
export const AUTH_REDIRECT = new InjectionToken<(url: string) => void>('AUTH_REDIRECT', {
  providedIn: 'root',
  factory: () => (url: string) => location.assign(url),
});

/** setTimeout's longest delay (about 24.8 days). */
const MAX_TIMER_MS = 2 ** 31 - 1;

type AuthStatus = 'unknown' | 'authenticated' | 'anonymous';

interface AuthState {
  user: Me | null;
  token: string | null;
  /** Epoch ms. */
  expiresAt: number | null;
  status: AuthStatus;
}

const initialState: AuthState = { user: null, token: null, expiresAt: null, status: 'unknown' };

/**
 * Who is logged in: the user, the token (kept in localStorage, so a reload keeps the session) and its expiry.
 * `restore()` runs before the first navigation (app initializer), so guards always see a settled status. Logging
 * out reloads the page on `/login`, which drops every root store, timer and socket of the session.
 */
export const AuthStore = signalStore(
  { providedIn: 'root' },
  withState(initialState),
  withComputed((store) => ({
    authenticated: computed(() => store.status() === 'authenticated'),
    isAdmin: computed(() => store.user()?.role === 'ADMIN'),
  })),
  withMethods((store) => {
    const api = inject(AuthApi);
    const redirect = inject(AUTH_REDIRECT);
    let timer: ReturnType<typeof setTimeout> | undefined;

    const anonymous = (): void => {
      clearTimeout(timer);
      clearToken();
      patchState(store, { user: null, token: null, expiresAt: null, status: 'anonymous' });
    };

    const logout = (reason?: LogoutReason): void => {
      anonymous();
      redirect(reason === 'expired' ? '/login?expired=1' : '/login');
    };

    const signIn = (token: string, expiresAt: number, user: Me): void => {
      patchState(store, { user, token, expiresAt, status: 'authenticated' });
      clearTimeout(timer);
      timer = setTimeout(() => logout('expired'), Math.min(Math.max(expiresAt - Date.now(), 0), MAX_TIMER_MS));
    };

    return {
      /** The token is missing or past its expiry. */
      isExpired(): boolean {
        const expiresAt = store.expiresAt();
        return !store.token() || expiresAt === null || expiresAt <= Date.now();
      },
      hasRole(...roles: Role[]): boolean {
        const role = store.user()?.role;
        return !!role && roles.includes(role);
      },
      /** The stored session, checked with the backend; anonymous when there is none or it is refused. */
      async restore(): Promise<void> {
        const saved = readToken();
        if (!saved || saved.expiresAt <= Date.now()) {
          anonymous();
          return;
        }
        patchState(store, { token: saved.token, expiresAt: saved.expiresAt });
        try {
          signIn(saved.token, saved.expiresAt, await firstValueFrom(api.me()));
        } catch {
          anonymous();
        }
      },
      /** Rejects with the HTTP error on wrong credentials. */
      async login(username: string, password: string): Promise<void> {
        const response = await firstValueFrom(api.login(username, password));
        const expiresAt = Date.parse(response.expiresAt);
        writeToken({ token: response.token, expiresAt });
        signIn(response.token, expiresAt, response.user);
      },
      logout,
    };
  }),
);
