import { HttpClient, provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { firstValueFrom } from 'rxjs';

import { authInterceptor } from './auth.interceptor';
import { AuthStore } from './auth.store';

describe('authInterceptor', () => {
  let http: HttpClient;
  let backend: HttpTestingController;
  let auth: { token: () => string | null; authenticated: () => boolean; logout: ReturnType<typeof vi.fn> };

  beforeEach(() => {
    auth = { token: () => 'jwt', authenticated: () => true, logout: vi.fn() };
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(withInterceptors([authInterceptor])),
        provideHttpClientTesting(),
        { provide: AuthStore, useValue: auth },
      ],
    });
    http = TestBed.inject(HttpClient);
    backend = TestBed.inject(HttpTestingController);
  });

  afterEach(() => backend.verify());

  it('adds the bearer token to backend calls', () => {
    http.get('/api/pipeline').subscribe();
    expect(backend.expectOne('/api/pipeline').request.headers.get('Authorization')).toBe('Bearer jwt');
  });

  it('sends no token with the login, nor without one', () => {
    http.post('/api/auth/login', {}).subscribe();
    expect(backend.expectOne('/api/auth/login').request.headers.has('Authorization')).toBe(false);

    auth.token = () => null;
    http.get('/api/pipeline').subscribe();
    expect(backend.expectOne('/api/pipeline').request.headers.has('Authorization')).toBe(false);
  });

  it('leaves other hosts alone', () => {
    http.get('https://example.org/api/x').subscribe();
    expect(backend.expectOne('https://example.org/api/x').request.headers.has('Authorization')).toBe(false);
  });

  it('logs out on a 401 and passes the error on', async () => {
    const call = firstValueFrom(http.get('/api/pipeline'));
    backend.expectOne('/api/pipeline').flush('expired', { status: 401, statusText: 'Unauthorized' });
    await expect(call).rejects.toMatchObject({ status: 401 });
    expect(auth.logout).toHaveBeenCalledWith('expired');
  });

  it('does not log out on a 403 or on a failed login', async () => {
    const forbidden = firstValueFrom(http.get('/api/harvest/runs/latest'));
    backend.expectOne('/api/harvest/runs/latest').flush('no', { status: 403, statusText: 'Forbidden' });
    await expect(forbidden).rejects.toMatchObject({ status: 403 });

    const login = firstValueFrom(http.post('/api/auth/login', {}));
    backend.expectOne('/api/auth/login').flush('wrong', { status: 401, statusText: 'Unauthorized' });
    await expect(login).rejects.toMatchObject({ status: 401 });
    expect(auth.logout).not.toHaveBeenCalled();
  });
});
