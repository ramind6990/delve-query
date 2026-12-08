import { inject } from '@angular/core';
import { CanActivateFn, Router } from '@angular/router';

import { Role } from './auth.models';
import { AuthStore } from './auth.store';

/** Where everyone lands after login, and where a page the role may not see sends them. */
export const HOME_URL = '/chat';

/** Logged in, else to the login page, coming back here afterwards. */
export const authGuard: CanActivateFn = (_route, state) =>
  inject(AuthStore).authenticated()
    || inject(Router).createUrlTree(['/login'], { queryParams: { returnUrl: state.url } });

/** The user has one of `roles`, else to the chat. Goes after {@link authGuard}. */
export function roleGuard(...roles: Role[]): CanActivateFn {
  return () => inject(AuthStore).hasRole(...roles) || inject(Router).parseUrl(HOME_URL);
}

/** The login page only while logged out. */
export const guestGuard: CanActivateFn = () =>
  !inject(AuthStore).authenticated() || inject(Router).parseUrl(HOME_URL);

/** `returnUrl` when it is a path of this app, else the home page (no open redirect). */
export function safeReturnUrl(returnUrl: string | null | undefined): string {
  return returnUrl && returnUrl.startsWith('/') && !returnUrl.startsWith('//') && !returnUrl.startsWith('/login')
    ? returnUrl
    : HOME_URL;
}
