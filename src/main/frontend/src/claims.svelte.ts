// The claims on the active sheet, newest first. Shared reactive state.
import { getJson, postJson } from './api/http';
import { SvelteSet } from 'svelte/reactivity';
import { session, figureDay } from './session.svelte';
import { loadVoidReasons } from './voidReasons.svelte';
import { hundredths, showHundredths } from './rates.svelte';

/** A claim; `number` is given when it is opened (sheet-wide `1`, `2`, ..., or, while period numbering is on, `<period name>-<n>` / `X-<n>`; none for a draft; a voided claim keeps the one it had, never reused); `amount` is the stored amount with two decimals, `date` is yyyy-mm-dd; `due` is the due fixed when it was settled (null while it is live); `openedBy` is the user who opened it (null if it was never opened; kept when it is voided), who cannot settle it; `stated` is whether its person's last statement bound it, to `statedDue` (null when that figure was n/a); `corrects` is, for a correction (a negative amount), the number of the SETTLED claim of the same person it corrects (null for any other claim); `dueBy` is its due-by (yyyy-mm-dd), fixed when it was created from its person's own terms, else their grade's, else the sheet's, in force on the day it was created (the sheet's today then); `log` is its status log, one line per status it has had, oldest first (`<STATUS> by <user> on <date> due=<due>`). */
/** A PENDING claim is one a clerk settled above the clerk limit, waiting for a steward to approve it (SETTLED) or reject it (back to OPEN); it counts like an OPEN one, at its live figure unless a statement binds it. */
/** A DELETED claim is a DRAFT that was deleted; it counts nowhere and can be restored to a DRAFT on the sheet's today it was deleted. */
/** A REVIEW claim is one opened with its due above the review threshold in force on its date: it has no number yet, counts in no total, and waits for a steward to review it (OPEN). */
export type ClaimStatus = 'DRAFT' | 'OPEN' | 'PENDING' | 'SETTLED' | 'VOID' | 'DELETED' | 'REVIEW';
export type Claim = { id: number; personId: number; amount: string; date: string; note: string; status: ClaimStatus; number: string | null; due: string | null; openedBy: string | null; stated: boolean; statedDue: string | null; corrects: string | null; dueBy: string; log: string[];
  /** The date an OPEN claim was deferred to (yyyy-mm-dd); null when it was never deferred. See isDeferred. */
  deferredUntil: string | null;
  /** How many proofs the claim has (0 until one is added). One due above the proof threshold in force on its date cannot be settled or approved without one. */
  proofs: number;
  /** How many of its proofs are of each kind (a proof added without a kind is a receipt). While the sheet's proof kinds are set, one due above the proof threshold needs one of each listed kind. */
  proofsByKind: Record<ProofKind, number>;
  /** The number of the claim this one was split off (null for one that was not split off another). */
  splitFrom: string | null;
  /** The user whose open editor locks the claim for everyone else (null when it is not locked). */
  lockedBy: string | null;
  /** Whether the claim was added while its period was soft-closed. */
  lateEntry: boolean;
  /** Whether a steward waived the claim's late charge: it bears none from then on, whatever its overdue state. */
  waived: boolean;
  /** Whether the claim is held (OPEN or PENDING only); it still counts in every total. */
  held: boolean;
  /** The last sheet's today a reminder was written for the claim (yyyy-mm-dd); null when never reminded. */
  reminded: string | null;
  /** The sheet's today the claim last went to REVIEW (yyyy-mm-dd); null when it never did.  See isReviewLate (rates). */
  reviewOn: string | null;
  /** The sheet's today the claim last went to PENDING (yyyy-mm-dd); null when it never did.  See isPendingLate (rates). */
  pendingOn: string | null;
  /** The user a steward assigned the claim's review to; null when never assigned (kept once the review is done). */
  reviewAssignee: string | null;
  /** The claim's external reference (null for none); unique on the sheet without regard to case. */
  ref: string | null;
  /** The claim's tags: trimmed, lower-cased, without repeats, sorted (empty for none). */
  tags: string[];
  /** The claim's comments, oldest first, each as `<user> on <date>: <text>`. */
  comments: string[];
  /** A DRAFT claim's lines, oldest first, each as `<label> <qty> x <unit>`; while it has any, its amount is their sum. */
  lines: string[];
  /** The number of the settle batch (bulk settle) that settled the claim; null when it was settled one at a time or not settled. */
  batch: number | null;
  /** The people the claim is shared with, in the order it was shared: each holds `share` percent (two decimals) of its due. */
  shares: ClaimShare[] };
/** A holder's share of a claim. */
export type ClaimShare = { personId: number; name: string; share: string };
/** The kinds a proof may have; one added with none chosen is a receipt. */
export const PROOF_KINDS = ['receipt', 'photo'] as const;
export type ProofKind = (typeof PROOF_KINDS)[number];
export type ClaimAction = 'open' | 'settle' | 'void' | 'approve' | 'reject' | 'resettle' | 'delete' | 'restore' | 'review';
export type ClaimInput = { amount: string; date: string; note: string; corrects: string; ref: string; tags: string };

/** `tags` is every tag ever used on the sheet, sorted. */
/** `lastBatch` is the number of the sheet's last settle batch (0 for none). */
export const claims = $state({ sheet: '', list: [] as Claim[], tags: [] as string[], lastBatch: 0 });

/** Adds the claim's tags to the sheet's tags used. */
function noteClaimTags(c: Claim): void {
  noteTags(c.tags);
}

/** Adds these tags (a claim's or a person's) to the sheet's tags used. */
export function noteTags(tags: string[] | undefined): void {
  const all = new Set([...claims.tags, ...(tags ?? [])]);
  if (all.size !== claims.tags.length) claims.tags = [...all].sort();
}

/** The ids of the claims ticked for a bulk action on the active sheet. */
export const selectedClaims = new SvelteSet<number>();

/** An amount as entered: 0.00 or more, with up to two decimals. */
export const AMOUNT = /^\d+(\.\d{1,2})?$/;

/** A claim form's amount: as AMOUNT, or negative for a correction. */
export const SIGNED_AMOUNT = /^-?\d+(\.\d{1,2})?$/;

/** Whether a claim is a correction: one with a negative amount. */
export function isCorrection(c: Claim): boolean {
  return c.amount.startsWith('-') && /[1-9]/.test(c.amount);
}

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}`;
}

/** Re-read the claims of `sheet` from the store. A reply for a sheet no longer active is dropped. */
export async function loadClaims(sheet: string): Promise<void> {
  if (claims.sheet !== sheet) {
    claims.sheet = sheet;
    claims.list = [];
    claims.tags = [];
    claims.lastBatch = 0;
    selectedClaims.clear();
  }
  if (!sheet) return;
  const [list, tags, batch] = await Promise.all([
    getJson<Claim[]>(`${base(sheet)}/claims`),
    getJson<string[]>(`${base(sheet)}/tags`),
    getJson<{ lastBatch: number }>(`${base(sheet)}/claims/settle-batch`),
  ]);
  if (session.sheet === sheet) {
    claims.list = list;
    claims.tags = tags;
    claims.lastBatch = batch.lastBatch;
  }
}

export async function addClaim(personId: number, input: ClaimInput): Promise<Claim> {
  const sheet = session.sheet;
  const c = await postJson<Claim>(`${base(sheet)}/people/${personId}/claims`, input, session.user);
  if (session.sheet === sheet && !claims.list.some((x) => x.id === c.id)) claims.list.unshift(c);
  if (session.sheet === sheet) noteClaimTags(c);
  return c;
}

export async function updateClaim(id: number, input: ClaimInput): Promise<Claim> {
  const sheet = session.sheet;
  const c = await postJson<Claim>(`${base(sheet)}/claims/${id}`, input, session.user);
  if (session.sheet === sheet) claims.list = claims.list.map((x) => (x.id === c.id ? c : x));
  if (session.sheet === sheet) noteClaimTags(c);
  return c;
}

/** Opens, settles, voids (a steward: a SETTLED one within 7 days of its settlement), approves or rejects (with a reason) a claim, or (a steward) re-settles a SETTLED one at today's figure; the store refuses a change its status does not allow. */
/** Open a claim's editor: the store locks the claim for everyone else, or refuses one that cannot be edited or another user holds. */
export async function lockClaim(id: number): Promise<Claim> {
  const sheet = session.sheet;
  const user = session.user;
  const was = claims.list.find((x) => x.id === id)?.lockedBy ?? null;
  // The editor opens at once; a refusal closes it again.
  claims.list = claims.list.map((x) => (x.id === id ? { ...x, lockedBy: user } : x));
  try {
    const c = await postJson<Claim>(`${base(sheet)}/claims/${id}/lock`, {}, user);
    if (session.sheet === sheet) claims.list = claims.list.map((x) => (x.id === c.id ? c : x));
    return c;
  } catch (e) {
    if (session.sheet === sheet) {
      claims.list = claims.list.map((x) => (x.id === id && x.lockedBy === user ? { ...x, lockedBy: was === user ? null : was } : x));
    }
    throw e;
  }
}

/** Cancel a claim's editor: the user's lock on it is released (at once on screen). */
export async function unlockClaim(id: number): Promise<void> {
  const sheet = session.sheet;
  claims.list = claims.list.map((x) => (x.id === id && x.lockedBy === session.user ? { ...x, lockedBy: null } : x));
  const c = await postJson<Claim>(`${base(sheet)}/claims/${id}/unlock`, {}, session.user);
  if (session.sheet === sheet) claims.list = claims.list.map((x) => (x.id === c.id ? c : x));
}

/** The sheet's today changed: the store released every lock on it. */
export function releaseLocks(): void {
  claims.list = claims.list.map((x) => (x.lockedBy === null ? x : { ...x, lockedBy: null }));
}

/** Changes a claim's status; `reason` is a reject's or void's reason, or the date (yyyy-mm-dd) a
 *  settle is made as of ('' for the sheet's today). */
export async function changeClaimStatus(id: number, action: ClaimAction, reason = ''): Promise<Claim> {
  const sheet = session.sheet;
  const body = action === 'reject' || action === 'void' ? { reason } : action === 'settle' && reason ? { on: reason } : {};
  const c = await postJson<Claim>(`${base(sheet)}/claims/${id}/${action}`, body, session.user);
  if (session.sheet === sheet) claims.list = claims.list.map((x) => (x.id === c.id ? c : x));
  // A void counts towards its reason in the summary.
  if (action === 'void') await loadVoidReasons(sheet).catch(() => {});
  return c;
}

/** A steward moves a DRAFT, OPEN or PENDING claim to another person; it then lists as that person's newest claim. */
export async function reassignClaim(id: number, personId: number): Promise<Claim> {
  const sheet = session.sheet;
  const c = await postJson<Claim>(`${base(sheet)}/claims/${id}/reassign`, { personId }, session.user);
  if (session.sheet === sheet) claims.list = [c, ...claims.list.filter((x) => x.id !== c.id)];
  return c;
}

/** Splits `amount` off an OPEN claim into a new OPEN claim of the same person (listed as their newest);
 *  the original keeps the rest and loses any figure a statement bound it to. The store refuses a claim
 *  that is not OPEN, deferred or in a closed period, an amount not above 0.00 and below the claim's, or
 *  a user whose role may not open a claim. */
export async function splitClaim(id: number, amount: string): Promise<Claim> {
  const sheet = session.sheet;
  const res = await postJson<{ original: Claim; split: Claim }>(`${base(sheet)}/claims/${id}/split`, { amount }, session.user);
  if (session.sheet === sheet) {
    claims.list = [res.split, ...claims.list.filter((x) => x.id !== res.split.id).map((x) => (x.id === res.original.id ? res.original : x))];
  }
  return res.split;
}

/** Part-settles an OPEN claim: splits `amount` off it exactly as splitClaim does and settles the new
 *  claim at once (it may go to PENDING by the clerk limit). The four-eyes and proof rules are judged on
 *  the original claim; any refusal refuses the whole action. */
export async function settlePartClaim(id: number, amount: string): Promise<Claim> {
  const sheet = session.sheet;
  const res = await postJson<{ original: Claim; split: Claim }>(`${base(sheet)}/claims/${id}/settle-part`, { amount }, session.user);
  if (session.sheet === sheet) {
    claims.list = [res.split, ...claims.list.filter((x) => x.id !== res.split.id).map((x) => (x.id === res.original.id ? res.original : x))];
  }
  return res.split;
}

/** Whether a claim is deferred: OPEN (or SETTLED while a statement bound it), deferred to a date after
 *  the sheet's today, and not bound by a statement. Until the sheet's today reaches that date it counts in
 *  no total, is not overdue, cannot be settled and is left unbound by a statement; from that day on it is
 *  an OPEN claim like any other. A claim a statement binds stays in the totals and can be settled: its
 *  deferral takes effect only once the binding ends (the statement is cancelled, or the next statement
 *  leaves it unbound). */
export function isDeferred(c: Claim): boolean {
  return (c.status === 'OPEN' || c.status === 'SETTLED') && !c.stated && c.deferredUntil !== null && c.deferredUntil > figureDay();
}

/** Defers an OPEN claim to `until` (yyyy-mm-dd), a date after the sheet's today; the store refuses a
 *  claim that is not OPEN, a date not after today, or a claim in a closed period. */
export async function deferClaim(id: number, until: string): Promise<Claim> {
  const sheet = session.sheet;
  const c = await postJson<Claim>(`${base(sheet)}/claims/${id}/defer`, { until }, session.user);
  if (session.sheet === sheet) claims.list = claims.list.map((x) => (x.id === c.id ? c : x));
  return c;
}

/** A steward re-dates an OPEN or PENDING claim to `date` (yyyy-mm-dd). Its due-by, and so its period
 *  and number, and any figure a statement bound stay as they were. The store refuses a claim due in a
 *  closed period, a new date after its person's retirement, and anyone but a steward. */
export async function redateClaim(id: number, date: string): Promise<Claim> {
  const sheet = session.sheet;
  const c = await postJson<Claim>(`${base(sheet)}/claims/${id}/redate`, { date }, session.user);
  if (session.sheet === sheet) claims.list = claims.list.map((x) => (x.id === c.id ? c : x));
  return c;
}

/** A steward sets a DRAFT, OPEN or PENDING claim's due-by to `date` (yyyy-mm-dd). It stays as set: a
 *  holiday added later does not move it; its period, overdue state, grace and late charge follow it.
 *  The store refuses anyone but a steward, any other status, and a claim or date in a closed period. */
export async function setClaimDueBy(id: number, date: string): Promise<Claim> {
  const sheet = session.sheet;
  const c = await postJson<Claim>(`${base(sheet)}/claims/${id}/due-by`, { date }, session.user);
  if (session.sheet === sheet) claims.list = claims.list.map((x) => (x.id === c.id ? c : x));
  return c;
}

/** A steward assigns a REVIEW claim's review to `user`. The store refuses a blank user, a claim in any
 *  other status, and anyone but a steward (by role or delegation). */
export async function assignReview(id: number, user: string): Promise<Claim> {
  const sheet = session.sheet;
  const c = await postJson<Claim>(`${base(sheet)}/claims/${id}/review-assign`, { user }, session.user);
  if (session.sheet === sheet) claims.list = claims.list.map((x) => (x.id === c.id ? c : x));
  return c;
}

/** Shares a claim with another person on the sheet at `share` percent; the store refuses a SETTLED,
 *  VOID or DELETED claim, the claim's own person, a person already holding a share, and shares
 *  totalling more than 100.00. */
export async function shareClaim(id: number, personId: number, share: string): Promise<Claim> {
  const sheet = session.sheet;
  const c = await postJson<Claim>(`${base(sheet)}/claims/${id}/share`, { personId, share }, session.user);
  if (session.sheet === sheet) claims.list = claims.list.map((x) => (x.id === c.id ? c : x));
  return c;
}

/** Raises a claim's proofs count by one, of a kind (none chosen: a receipt); the store refuses a SETTLED or VOID claim, or one in a closed period. */
export async function addProof(id: number, kind?: ProofKind): Promise<Claim> {
  const sheet = session.sheet;
  const c = await postJson<Claim>(`${base(sheet)}/claims/${id}/proof`, kind ? { kind } : {}, session.user);
  if (session.sheet === sheet) claims.list = claims.list.map((x) => (x.id === c.id ? c : x));
  return c;
}

/** Adds a comment to a claim, kept with the user and the sheet's today; the store refuses an empty one. */
export async function commentClaim(id: number, text: string): Promise<Claim> {
  const sheet = session.sheet;
  const c = await postJson<Claim>(`${base(sheet)}/claims/${id}/comment`, { text }, session.user);
  if (session.sheet === sheet) claims.list = claims.list.map((x) => (x.id === c.id ? c : x));
  return c;
}

/** Adds a line to a DRAFT claim: a label, a whole quantity (at least 1) and a unit amount; the claim's amount becomes its lines' total. */
export async function addClaimLine(id: number, label: string, qty: string, unit: string): Promise<Claim> {
  const sheet = session.sheet;
  const c = await postJson<Claim>(`${base(sheet)}/claims/${id}/line`, { label, qty, unit }, session.user);
  if (session.sheet === sheet) claims.list = claims.list.map((x) => (x.id === c.id ? c : x));
  return c;
}

/** A steward waives an OPEN or PENDING claim's late charge; the store refuses anyone else, a claim in
 *  any other status, and one already waived. */
export async function waiveClaim(id: number): Promise<Claim> {
  const sheet = session.sheet;
  const c = await postJson<Claim>(`${base(sheet)}/claims/${id}/waive`, {}, session.user);
  if (session.sheet === sheet) claims.list = claims.list.map((x) => (x.id === c.id ? c : x));
  return c;
}

/** Holds an OPEN or PENDING claim, or releases a held one; the store refuses a claim in any other status. */
export async function toggleClaimHold(id: number): Promise<Claim> {
  const sheet = session.sheet;
  const c = await postJson<Claim>(`${base(sheet)}/claims/${id}/hold`, {}, session.user);
  if (session.sheet === sheet) claims.list = claims.list.map((x) => (x.id === c.id ? c : x));
  return c;
}

/** Reminds an OPEN or PENDING claim; the store refuses one in any other status, or one already reminded on the sheet's today. */
export async function remindClaim(id: number): Promise<Claim> {
  const sheet = session.sheet;
  const c = await postJson<Claim>(`${base(sheet)}/claims/${id}/remind`, {}, session.user);
  if (session.sheet === sheet) claims.list = claims.list.map((x) => (x.id === c.id ? c : x));
  return c;
}

/** Only OPEN, PENDING and SETTLED claims count toward the totals. */
export function counts(c: Claim): boolean {
  return c.status === 'OPEN' || c.status === 'PENDING' || c.status === 'SETTLED';
}

/** The claims of one person, newest first. */
export function claimsOf(personId: number): Claim[] {
  return claims.list.filter((c) => c.personId === personId);
}

/** The amounts of the claims that count (OPEN, PENDING and SETTLED), corrections included, added up exactly (in cents), shown with two decimals. */
export function sumAmounts(list: Claim[]): string {
  let cents = 0n;
  for (const c of list.filter(counts)) cents += hundredths(c.amount);
  return showHundredths(cents);
}

/** Opens the selected claims together; the store opens each it can, in list order, and leaves the rest. */
export async function bulkOpen(ids: number[]): Promise<{ opened: number; refused: number }> {
  const sheet = session.sheet;
  const res = await postJson<{ opened: number; refused: number }>(`${base(sheet)}/claims/open`, { ids }, session.user);
  if (session.sheet === sheet) {
    selectedClaims.clear();
    await loadClaims(sheet);
  }
  return res;
}

/** Settles the selected claims together, by the signed-in user; the store settles each it can (one
 *  that goes to PENDING counts as settled), in list order, and leaves the rest. */
export async function bulkSettle(ids: number[]): Promise<{ settled: number; refused: number }> {
  const sheet = session.sheet;
  const res = await postJson<{ settled: number; refused: number }>(`${base(sheet)}/claims/settle`, { ids }, session.user);
  if (session.sheet === sheet) {
    selectedClaims.clear();
    await loadClaims(sheet);
  }
  return res;
}

/** Moves the selected claims to one person together; the store moves each it can, in list order, by
 *  the rules of moving one claim, and leaves the rest. */
export async function bulkReassign(ids: number[], personId: number): Promise<{ reassigned: number; refused: number }> {
  const sheet = session.sheet;
  const res = await postJson<{ reassigned: number; refused: number }>(`${base(sheet)}/claims/reassign`, { ids, personId }, session.user);
  if (session.sheet === sheet) {
    selectedClaims.clear();
    await loadClaims(sheet);
  }
  return res;
}

/** Re-dates the selected claims to `date` (yyyy-mm-dd) together; the store re-dates each it can, in
 *  list order, by the rules of re-dating one claim, and leaves the rest. */
export async function bulkRedate(ids: number[], date: string): Promise<{ redated: number; refused: number }> {
  const sheet = session.sheet;
  const res = await postJson<{ redated: number; refused: number }>(`${base(sheet)}/claims/redate`, { ids, date }, session.user);
  if (session.sheet === sheet) {
    selectedClaims.clear();
    await loadClaims(sheet);
  }
  return res;
}

/** Voids the selected claims together with `reason` (blank: none); the store voids each it can, in
 *  list order, exactly as voiding it alone, and leaves the rest. */
export async function bulkVoid(ids: number[], reason: string): Promise<{ voided: number; refused: number }> {
  const sheet = session.sheet;
  const res = await postJson<{ voided: number; refused: number }>(`${base(sheet)}/claims/void`, { ids, reason }, session.user);
  if (session.sheet === sheet) {
    selectedClaims.clear();
    await loadClaims(sheet);
    await loadVoidReasons(sheet).catch(() => {});
  }
  return res;
}
