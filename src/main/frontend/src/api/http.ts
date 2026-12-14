// The app's fetch surface. A non-2xx REJECTS, so callers surface the failure instead of a silent
// `if (res.ok)` that leaves the UI showing stale data. The signed-in name travels as X-User.
import { session } from '../session.svelte';

/** A non-2xx response; `status` lets a caller tell one refusal from another. */
export class HttpError extends Error {
  /** `body` is the response's JSON, when it sent any (a refused save may send what is stored now). */
  constructor(message: string, readonly status: number, readonly body: unknown = null) {
    super(message);
  }
}

async function send<T>(path: string, init: RequestInit = {}): Promise<T> {
  const headers = new Headers(init.headers);
  if (session.user) headers.set('X-User', session.user);
  // a screen shown as of a date reads the sheet as it stood then; the server refuses its changes
  if (session.asOf) headers.set('X-As-Of', session.asOf);
  // a screen previewing a date reads every figure as if it were the sheet's today; changes ignore it
  if (session.preview) headers.set('X-Preview', session.preview);
  const res = await fetch(path, { ...init, headers });
  if (!res.ok) {
    const body = (res.headers.get('Content-Type') ?? '').includes('json') ? await res.json().catch(() => null) : null;
    throw new HttpError(`${init.method ?? 'GET'} ${path} -> ${res.status}`, res.status, body);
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

export function putJson<T>(path: string, body: unknown): Promise<T> {
  return send<T>(path, {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body),
  });
}
