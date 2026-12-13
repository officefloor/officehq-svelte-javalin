// The app's fetch surface. A non-2xx REJECTS, so useQuery/useMutation surface the failure instead
// of a silent `if (res.ok)` that leaves the UI showing stale data.
/** A non-2xx reply; `status` lets callers tell e.g. a conflict (409) from other failures, and
 *  `body` is the reply's JSON body when it had one (null otherwise). */
export class HttpError extends Error {
  constructor(message: string, readonly status: number, readonly body: unknown = null) {
    super(message);
  }
}

/** The as-of date the screen shows its sheet at (yyyy-mm-dd), sent with every request; '' for none.
 *  The store serves every read as the sheet stood at the end of that date and refuses every change. */
let asOfDate = '';

export function setAsOfHeader(date: string): void {
  asOfDate = date;
}

/** The preview date the screen shows its sheet at (yyyy-mm-dd), sent with every read; '' for none.
 *  The store serves every read from the sheet's current records with that date as its today; a change
 *  is not sent with it, so it goes through on the sheet's real today. */
let previewDate = '';

export function setPreviewHeader(date: string): void {
  previewDate = date;
}

async function send<T>(path: string, init?: RequestInit): Promise<T> {
  const headers = new Headers(init?.headers);
  if (asOfDate) headers.set('X-AsOf', asOfDate);
  if (previewDate && (init?.method ?? 'GET') === 'GET') headers.set('X-Preview', previewDate);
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

export function postJson<T>(path: string, body: unknown, user?: string): Promise<T> {
  return send<T>(path, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Accept: 'application/json', ...(user ? { 'X-User': user } : {}) },
    body: JSON.stringify(body),
  });
}

/** Whether a failure is the store refusing a change to a claim due inside a closed period. */
export function isPeriodClosed(e: unknown): boolean {
  if (!(e instanceof HttpError) || e.status !== 409) return false;
  const details = (e.body as { details?: { reason?: string } } | null)?.details;
  return details?.reason === 'PERIOD_CLOSED';
}

/** Whether a failure is the store refusing to open a claim past its period's cap on open claims. */
export function isPeriodCap(e: unknown): boolean {
  if (!(e instanceof HttpError) || e.status !== 409) return false;
  const details = (e.body as { details?: { reason?: string } } | null)?.details;
  return details?.reason === 'PERIOD_CAP';
}

/** Whether a failure is the store refusing a claim dated after its person's retirement date. */
export function isPersonRetired(e: unknown): boolean {
  if (!(e instanceof HttpError) || e.status !== 409) return false;
  const details = (e.body as { details?: { reason?: string } } | null)?.details;
  return details?.reason === 'PERSON_RETIRED';
}

/** Whether a failure is the store refusing a clerk's settling of a claim due above the clerk limit. */
export function isClerkLimit(e: unknown): boolean {
  if (!(e instanceof HttpError) || e.status !== 403) return false;
  const details = (e.body as { details?: { reason?: string } } | null)?.details;
  return details?.reason === 'CLERK_LIMIT';
}

/** Whether a failure is the store refusing to settle or approve a claim due above the proof threshold that has no proof. */
export function isNeedsProof(e: unknown): boolean {
  if (!(e instanceof HttpError) || e.status !== 409) return false;
  const details = (e.body as { details?: { reason?: string } } | null)?.details;
  return details?.reason === 'NEEDS_PROOF';
}

/** The proof kind a claim lacks when the store refuses to settle or approve it for want of a proof of
 *  each of the sheet's proof kinds; null for any other failure. */
export function neededProofKind(e: unknown): string | null {
  if (!(e instanceof HttpError) || e.status !== 409) return null;
  const details = (e.body as { details?: { reason?: string; kind?: string } } | null)?.details;
  return details?.reason === 'NEEDS_PROOF_KIND' ? (details.kind ?? '') : null;
}

/** Whether a failure is the store refusing to void a SETTLED claim more than 7 days after its settlement. */
export function isVoidWindow(e: unknown): boolean {
  if (!(e instanceof HttpError) || e.status !== 409) return false;
  const details = (e.body as { details?: { reason?: string } } | null)?.details;
  return details?.reason === 'VOID_WINDOW';
}

/** Whether a failure is the store refusing a settle as of a date after today or before the claim existed. */
export function settleOnReason(e: unknown): string | null {
  if (!(e instanceof HttpError) || e.status !== 409) return null;
  const reason = (e.body as { details?: { reason?: string } } | null)?.details?.reason;
  return reason === 'SETTLE_AFTER_TODAY' || reason === 'SETTLE_BEFORE_CLAIM' ? reason : null;
}

/** Whether a failure is the store refusing an approval or rejection by a user who is not a steward. */
export function isNotSteward(e: unknown): boolean {
  if (!(e instanceof HttpError) || e.status !== 403) return false;
  const details = (e.body as { details?: { reason?: string } } | null)?.details;
  return details?.reason === 'NOT_STEWARD';
}

/** Whether a failure is the store refusing an action the permission matrix does not allow the user's role. */
export function isNotAllowed(e: unknown): boolean {
  if (!(e instanceof HttpError) || e.status !== 403) return false;
  const details = (e.body as { details?: { reason?: string } } | null)?.details;
  return details?.reason === 'NOT_ALLOWED';
}

/** Whether a failure is the store refusing an edit that types another amount than a claim's lines add up to. */
export function isClaimLined(e: unknown): boolean {
  if (!(e instanceof HttpError) || e.status !== 409) return false;
  const details = (e.body as { details?: { reason?: string } } | null)?.details;
  return details?.reason === 'CLAIM_HAS_LINES';
}

/** Whether a failure is the store refusing a claim whose editor another user has open (the claim is locked). */
export function isClaimLocked(e: unknown): boolean {
  if (!(e instanceof HttpError) || e.status !== 409) return false;
  const details = (e.body as { details?: { reason?: string } } | null)?.details;
  return details?.reason === 'CLAIM_LOCKED';
}

/** The store refused a void: while the sheet has void reasons, one from the list is required. */
export function isNeedsVoidReason(e: unknown): boolean {
  if (!(e instanceof HttpError)) return false;
  const details = (e.body as { details?: { reason?: string } } | null)?.details;
  return details?.reason === 'NEEDS_VOID_REASON';
}
