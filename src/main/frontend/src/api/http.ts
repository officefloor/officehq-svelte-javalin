// The app's fetch surface. A non-2xx REJECTS, so useQuery/useMutation surface the failure instead
// of a silent `if (res.ok)` that leaves the UI showing stale data.
import { tick } from 'svelte';
import { session } from '../session.svelte';

// The requests in flight. A screen reloads in steps (the sheet's load, then each part's reads), so
// something built from what is on screen (an export) waits for `settled()` first.
const inFlight = new Set<Promise<unknown>>();

/** Resolves once no request is in flight and the screen has caught up with the last of them. */
export async function settled(): Promise<void> {
  do {
    await Promise.allSettled([...inFlight]);
    // A macrotask: every handler chained on those requests (the state they set) has run by then.
    await new Promise((resolve) => setTimeout(resolve, 0));
    await tick();
  } while (inFlight.size > 0);
}

/** A non-2xx response; `status` lets a caller tell a refusal (e.g. 409) from a failure. */
export class HttpError extends Error {
  constructor(
    message: string,
    readonly status: number,
    readonly detail = '', // the response's body: the server's reason for the refusal
  ) {
    super(message);
  }
}

function send<T>(path: string, init?: RequestInit): Promise<T> {
  const request = fetchJson<T>(path, init);
  inFlight.add(request);
  void request.then(
    () => inFlight.delete(request),
    () => inFlight.delete(request),
  );
  return request;
}

async function fetchJson<T>(path: string, init?: RequestInit): Promise<T> {
  const headers = new Headers(init?.headers);
  if (session.user) headers.set('X-User', session.user);
  // A screen showing the sheet as of a date reads it as it stood then; the server refuses its changes.
  if (session.asof) headers.set('X-As-Of', session.asof);
  // A screen previewing a date reads the sheet's current records with that date as its today.
  if (session.preview) headers.set('X-Preview', session.preview);
  const res = await fetch(path, { ...init, headers });
  if (!res.ok) {
    throw new HttpError(`${init?.method ?? 'GET'} ${path} -> ${res.status}`, res.status, await res.text().catch(() => ''));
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
