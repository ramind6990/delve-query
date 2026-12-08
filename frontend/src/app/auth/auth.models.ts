/** What a user may do: ADMIN everything, STAFF the chat only (backend `Role`). */
export type Role = 'ADMIN' | 'STAFF';

/** The logged-in user (`GET /api/auth/me`). */
export interface Me {
  id: number;
  username: string;
  role: Role;
}

/** `POST /api/auth/login`. */
export interface LoginResponse {
  token: string;
  /** ISO instant; the token is refused after it. */
  expiresAt: string;
  user: Me;
}

/** Why the user was logged out, shown on the login page. */
export type LogoutReason = 'expired';
