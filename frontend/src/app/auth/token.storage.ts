const KEY = 'delveq.auth';

/** The token kept across reloads, with when it expires (epoch ms). */
export interface StoredToken {
  token: string;
  expiresAt: number;
}

export function readToken(): StoredToken | null {
  try {
    const raw = localStorage.getItem(KEY);
    if (!raw) return null;
    const value: unknown = JSON.parse(raw);
    if (
      value && typeof value === 'object' && 'token' in value && typeof value.token === 'string'
      && 'expiresAt' in value && typeof value.expiresAt === 'number'
    ) {
      return { token: value.token, expiresAt: value.expiresAt };
    }
    return null;
  } catch {
    return null;
  }
}

export function writeToken(token: StoredToken): void {
  try {
    localStorage.setItem(KEY, JSON.stringify(token));
  } catch {
    // storage blocked: the session lasts until the page is reloaded
  }
}

export function clearToken(): void {
  try {
    localStorage.removeItem(KEY);
  } catch {
    // nothing stored
  }
}
