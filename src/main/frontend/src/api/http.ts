// The app's fetch surface. A non-2xx REJECTS, so useQuery/useMutation surface the failure instead
// of a silent `if (res.ok)` that leaves the UI showing stale data.
/** A non-2xx reply, carrying its status so a caller can tell a refusal (e.g. 409) apart. */
export class HttpError extends Error {
  constructor(readonly status: number, message: string) {
    super(message);
  }
}

import { asOf } from '../asof.svelte';
import { preview } from '../preview.svelte';

async function send<T>(path: string, init?: RequestInit): Promise<T> {
  // A screen viewing an as-of date reads the sheet as of that date, and says so with every change
  // (which the server refuses).
  const date = asOf.date;
  if (date !== null) {
    if ((init?.method ?? 'GET') === 'GET') path += (path.includes('?') ? '&' : '?') + 'asof=' + encodeURIComponent(date);
    init = { ...init, headers: { ...(init?.headers as Record<string, string> | undefined), 'X-As-Of': date } };
  } else if (preview.date !== null && (init?.method ?? 'GET') === 'GET') {
    // A screen previewing a date reads the sheet's current records as if that date were its today; its
    // changes are made as usual, at the sheet's real today.
    path += (path.includes('?') ? '&' : '?') + 'preview=' + encodeURIComponent(preview.date);
  }
  const res = await fetch(path, init);
  if (!res.ok) {
    throw new HttpError(res.status, `${init?.method ?? 'GET'} ${path} -> ${res.status}`);
  }
  return res.status === 204 ? (undefined as T) : ((await res.json()) as T);
}

export function getJson<T>(path: string): Promise<T> {
  return send<T>(path);
}

export function postJson<T>(path: string, body: unknown): Promise<T> {
  return send<T>(path, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body),
  });
}
