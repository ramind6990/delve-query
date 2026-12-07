import { HttpErrorResponse } from '@angular/common/http';

/** A readable message from a failed call. The backend answers errors with a plain-text body. */
export function apiErrorMessage(error: unknown): string {
  if (error instanceof HttpErrorResponse) {
    const body: unknown = error.error;
    if (typeof body === 'string' && body.trim()) return body.trim();
    if (body && typeof body === 'object' && 'text' in body && typeof body.text === 'string' && body.text.trim()) {
      return body.text.trim();
    }
    if (error.status === 0) return 'Backend not reachable.';
    return `${error.status} ${error.statusText || 'error'}`;
  }
  return error instanceof Error ? error.message : String(error);
}

/** 409: the backend is busy with something else, or the step's prerequisite is missing. */
export function isConflict(error: unknown): boolean {
  return error instanceof HttpErrorResponse && error.status === 409;
}
