import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';

import { AUTH_REDIRECT, AuthStore } from './auth.store';
import { readToken, writeToken } from './token.storage';

describe('AuthStore', () => {
  let store: InstanceType<typeof AuthStore>;
  let backend: HttpTestingController;
  let redirect: ReturnType<typeof vi.fn>;

  const me = { id: 1, username: 'admin', role: 'ADMIN' as const };

  beforeEach(() => {
    localStorage.clear();
    redirect = vi.fn();
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting(), { provide: AUTH_REDIRECT, useValue: redirect }],
    });
    store = TestBed.inject(AuthStore);
    backend = TestBed.inject(HttpTestingController);
  });

  afterEach(() => {
    backend.verify();
    localStorage.clear();
  });

  it('logs in and keeps the token', async () => {
    const expiresAt = new Date(Date.now() + 3_600_000).toISOString();
    const done = store.login('admin', 'admin');
    const req = backend.expectOne('/api/auth/login');
    expect(req.request.body).toEqual({ username: 'admin', password: 'admin' });
    req.flush({ token: 'jwt', expiresAt, user: me });
    await done;

    expect(store.authenticated()).toBe(true);
    expect(store.isAdmin()).toBe(true);
    expect(store.hasRole('STAFF')).toBe(false);
    expect(store.isExpired()).toBe(false);
    expect(readToken()).toEqual({ token: 'jwt', expiresAt: Date.parse(expiresAt) });
  });

  it('restores a stored session with /me', async () => {
    writeToken({ token: 'jwt', expiresAt: Date.now() + 3_600_000 });
    const done = store.restore();
    backend.expectOne('/api/auth/me').flush({ ...me, role: 'STAFF' });
    await done;
    expect(store.authenticated()).toBe(true);
    expect(store.isAdmin()).toBe(false);
  });

  it('is anonymous with an expired or refused token', async () => {
    writeToken({ token: 'old', expiresAt: Date.now() - 1 });
    await store.restore();
    expect(store.status()).toBe('anonymous');
    expect(readToken()).toBeNull();

    writeToken({ token: 'jwt', expiresAt: Date.now() + 3_600_000 });
    const done = store.restore();
    backend.expectOne('/api/auth/me').flush('no', { status: 401, statusText: 'Unauthorized' });
    await done;
    expect(store.status()).toBe('anonymous');
    expect(readToken()).toBeNull();
  });

  it('logs out: forgets the token and reloads on the login page', () => {
    writeToken({ token: 'jwt', expiresAt: Date.now() + 3_600_000 });
    store.logout('expired');
    expect(readToken()).toBeNull();
    expect(store.authenticated()).toBe(false);
    expect(redirect).toHaveBeenCalledWith('/login?expired=1');
    store.logout();
    expect(redirect).toHaveBeenLastCalledWith('/login');
  });
});
