import { TestBed } from '@angular/core/testing';
import { ActivatedRouteSnapshot, CanActivateFn, Router, RouterStateSnapshot, UrlTree, provideRouter } from '@angular/router';

import { authGuard, guestGuard, roleGuard, safeReturnUrl } from './auth.guards';
import { Role } from './auth.models';
import { AuthStore } from './auth.store';

describe('auth guards', () => {
  let role: Role | null;

  beforeEach(() => {
    role = null;
    TestBed.configureTestingModule({
      providers: [
        provideRouter([]),
        {
          provide: AuthStore,
          useValue: {
            authenticated: () => role !== null,
            hasRole: (...roles: Role[]) => role !== null && roles.includes(role),
          },
        },
      ],
    });
  });

  function run(guard: CanActivateFn, url = '/harvest'): true | string {
    const result = TestBed.runInInjectionContext(() =>
      guard({} as ActivatedRouteSnapshot, { url } as RouterStateSnapshot),
    );
    if (result === true) return true;
    return TestBed.inject(Router).serializeUrl(result as UrlTree);
  }

  it('sends a logged-out user to the login page, with the way back', () => {
    expect(run(authGuard, '/harvest?step=documents')).toBe('/login?returnUrl=%2Fharvest%3Fstep%3Ddocuments');
    role = 'STAFF';
    expect(run(authGuard)).toBe(true);
  });

  it('keeps STAFF to the chat and lets ADMIN in', () => {
    role = 'STAFF';
    expect(run(roleGuard('ADMIN'))).toBe('/chat');
    role = 'ADMIN';
    expect(run(roleGuard('ADMIN'))).toBe(true);
  });

  it('shows the login page only while logged out', () => {
    expect(run(guestGuard)).toBe(true);
    role = 'ADMIN';
    expect(run(guestGuard)).toBe('/chat');
  });

  it('returns only to paths of this app', () => {
    expect(safeReturnUrl('/knowledge')).toBe('/knowledge');
    expect(safeReturnUrl(undefined)).toBe('/chat');
    expect(safeReturnUrl('https://evil.example')).toBe('/chat');
    expect(safeReturnUrl('//evil.example')).toBe('/chat');
    expect(safeReturnUrl('/login?expired=1')).toBe('/chat');
  });
});
