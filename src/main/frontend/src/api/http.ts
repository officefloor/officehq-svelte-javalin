import { view } from '../state/view.svelte';
// The app's fetch surface. A non-2xx REJECTS, so useQuery/useMutation surface the failure instead
// of a silent `if (res.ok)` that leaves the UI showing stale data.
/** A non-2xx reply; `status` lets a caller tell a refusal (e.g. 409) from other failures, and
 *  `body` is the reply's JSON, when it had any. */
export class HttpError extends Error {
  constructor(message: string, readonly status: number, readonly body: unknown = null) {
    super(message);
  }
}

async function send<T>(path: string, init?: RequestInit): Promise<T> {
  // The screen's as-of date goes with every request: the server shows the sheet as of then.
  const headers = new Headers(init?.headers);
  if (view.asOf) headers.set('X-As-Of', view.asOf);
  // The screen's preview date too: the server works its figures out as if today were then.
  if (view.preview) headers.set('X-Preview', view.preview);
  const res = await fetch(path, { ...init, headers });
  if (!res.ok) {
    const body = (res.headers.get('Content-Type') ?? '').includes('json') ? await res.json().catch(() => null) : null;
    throw new HttpError(`${init?.method ?? 'GET'} ${path} -> ${res.status}`, res.status, body);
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
