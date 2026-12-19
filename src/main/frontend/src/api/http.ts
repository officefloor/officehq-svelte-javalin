import { session } from '../state/session.svelte';

// The app's fetch surface. A non-2xx REJECTS, so useQuery/useMutation surface the failure instead
// of a silent `if (res.ok)` that leaves the UI showing stale data. Every request carries the
// signed-in user's name.
/** A request the server answered with a non-2xx status. */
export class HttpError extends Error {
  constructor(
    message: string,
    readonly status: number,
    /** The parsed JSON body of the answer, when it had one. */
    readonly body: unknown = undefined,
  ) {
    super(message);
  }
}

async function send<T>(path: string, init?: RequestInit): Promise<T> {
  const headers = new Headers(init?.headers);
  if (session.user) headers.set('X-User', session.user);
  // While the screen shows the sheet as of a date, reads see it as it stood then and changes are refused.
  if (session.asOf && !headers.has('X-As-Of')) headers.set('X-As-Of', session.asOf);
  // While the screen has a preview date, reads see the sheet's records as if its today were that date;
  // changes are not sent it: they use the sheet's real today.
  if (session.preview && (init?.method ?? 'GET') === 'GET' && !headers.has('X-Preview')) headers.set('X-Preview', session.preview);
  const res = await fetch(path, { ...init, headers });
  if (!res.ok) {
    const body: unknown = await res.json().catch(() => undefined);
    throw new HttpError(`${init?.method ?? 'GET'} ${path} -> ${res.status}`, res.status, body);
  }
  return res.status === 204 ? (undefined as T) : ((await res.json()) as T);
}

export function getJson<T>(path: string): Promise<T> {
  return send<T>(path);
}

export function postJson<T>(path: string, body: unknown, extraHeaders: Record<string, string> = {}): Promise<T> {
  return send<T>(path, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', ...extraHeaders },
    body: JSON.stringify(body),
  });
}
