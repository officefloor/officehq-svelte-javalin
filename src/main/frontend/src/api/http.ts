// The app's fetch surface. A non-2xx REJECTS, so useQuery/useMutation surface the failure instead
// of a silent `if (res.ok)` that leaves the UI showing stale data.
// The signed-in name travels with every request as X-User (sign-in is by name only).
let user: string | null = null;

export function setUser(name: string | null): void {
  user = name;
}

// The screen's as-of date travels with every request as X-As-Of: reads answer as the sheet stood at
// the end of that date, and every change is refused while it is set.
let asOf: string | null = null;

export function setAsOfHeader(date: string | null): void {
  asOf = date;
}

// The screen's preview date travels with every request as X-Preview: reads answer over the sheet's
// current records as if its today were that date; a change still uses the sheet's real today.
let preview: string | null = null;

export function setPreviewHeader(date: string | null): void {
  preview = date;
}

/** A non-2xx response; `status` is its HTTP status, `body` its JSON body (null when it has none). */
export class HttpError extends Error {
  constructor(message: string, readonly status: number, readonly body: unknown = null) {
    super(message);
  }
}

async function send<T>(path: string, init?: RequestInit): Promise<T> {
  const headers = new Headers(init?.headers);
  if (user) headers.set('X-User', user);
  if (asOf) headers.set('X-As-Of', asOf);
  if (preview) headers.set('X-Preview', preview);
  const res = await fetch(path, { ...init, headers });
  if (!res.ok) {
    const body: unknown = await res.json().catch(() => null);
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

export function putJson<T>(path: string, body: unknown): Promise<T> {
  return send<T>(path, {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body),
  });
}
