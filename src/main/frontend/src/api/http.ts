// The app's fetch surface. A non-2xx REJECTS, so useQuery/useMutation surface the failure instead
// of a silent `if (res.ok)` that leaves the UI showing stale data.
// Who is acting: sent with every request so the server can attribute what it records (the audit
// file). URI-encoded, since a header carries only ASCII.
let actingUser: string | null = null;

export function setActingUser(user: string | null): void {
  actingUser = user;
}

// The as-of date the screen shows the sheet at: sent with every request while it is set, so a
// read answers as the sheet stood then and a change is refused.
let asOfDate: string | null = null;

export function setAsOfDate(date: string | null): void {
  asOfDate = date;
}

// The preview date this screen shows its figures at (as if it were the sheet's today): sent with
// every request while it is set, so the figures the server works out (other sheets') use it too.
// A change ignores it: it always uses the sheet's real today.
let previewDate: string | null = null;

export function setPreviewDate(date: string | null): void {
  previewDate = date;
}

async function send<T>(path: string, init?: RequestInit): Promise<T> {
  const headers = new Headers(init?.headers);
  if (actingUser !== null) headers.set('X-User', encodeURIComponent(actingUser));
  if (asOfDate !== null) headers.set('X-As-Of', asOfDate);
  if (previewDate !== null) headers.set('X-Preview', previewDate);
  const res = await fetch(path, { ...init, headers });
  if (!res.ok) {
    throw new Error((await message(res)) || `${init?.method ?? 'GET'} ${path} -> ${res.status}`);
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

// The reason the server gave for a refusal: Javalin's error body is JSON with a `title`, or text.
async function message(res: Response): Promise<string> {
  const text = await res.text().catch(() => '');
  try {
    const body = JSON.parse(text) as { title?: unknown };
    if (typeof body.title === 'string') return body.title;
  } catch {
    // not JSON: the text itself
  }
  return text.trim();
}
