import { getJson, postJson } from './http';

export interface Claim {
  id: number;
  personId: number;
  /** Two decimals, e.g. "10.00". */
  amount: string;
  /** YYYY-MM-DD */
  date: string;
  note: string;
  status: ClaimStatus;
  /** The claim's number, given when it is opened: the sheet-wide number of its fiscal year (FY2026-12;
   *  older claims keep a plain 12), or with period
   *  numbering its period's name and number (P1-3, X-2 in no period); null for a draft. */
  number: string | null;
  /** The due fixed when the claim was settled, two decimals; null when it has none (its due is live). */
  settledDue: string | null;
  /** The signed-in user who opened the claim; null until it is opened. That user may not settle it. */
  openedBy: string | null;
  /** The signed-in user who last edited the claim (its form or its row's amount entry); null when
   *  never edited. Like the opener, that user may not settle or approve it. */
  editedBy: string | null;
  /** Whether the person's last statement bound the claim to a figure. */
  stated: boolean;
  /** The figure the last statement bound the claim to, two decimals; null when it had none (n/a) or
   *  the claim is not bound. */
  statedDue: string | null;
  /** For a correction (a negative amount): the number of the SETTLED claim of the same person it
   *  corrects; null for any other claim. */
  corrects: string | null;
  /** For a correction: the date (YYYY-MM-DD) of the claim it corrects, which it rounds by; null
   *  for any other claim. */
  correctsDate: string | null;
  /** YYYY-MM-DD: the date the claim is due by, fixed when it was created as the terms-th business day
   *  after its date (skipping weekends and the sheet's holidays then), from the terms of its
   *  person's grade in force on its date; it does not change later. */
  dueBy: string;
  /** The claim's status log, oldest first: one line per status it has had, as
   *  "<STATUS> by <user> on <YYYY-MM-DD> due=<due>" (the due as computed when the change was made). */
  log: string[];
  /** YYYY-MM-DD: the date an OPEN claim was deferred until; null when it was never deferred. */
  deferredUntil: string | null;
  /** How many proofs the claim has; one with a due above the proof threshold in force on its date
   *  cannot be settled or approved while it has none. */
  proofs: number;
  /** How many of the proofs are photos; the rest are receipts. */
  photoProofs: number;
  /** The number of the claim this one was split from; null for any claim not made by a split. */
  splitFrom: string | null;
  /** The user whose open editor holds the claim: no other user may open its editor until that user
   *  saves or cancels it, or the sheet's today changes; null when none does. */
  lockedBy: string | null;
  /** Whether the claim was added while the period its due-by falls in was soft-closed (a split-off claim keeps its original's). */
  lateEntry: boolean;
  /** YYYY-MM-DD: the last sheet-today a reminder was written for the claim; null when never reminded. */
  remindedOn: string | null;
  /** Whether a steward waived the claim's late charge: a waived claim bears none from then on. */
  waived: boolean;
  /** Whether the claim is held: a held claim still counts in every total. */
  held: boolean;
  /** The user a steward assigned the claim's review to; null when none. It stays once the claim is reviewed. */
  reviewAssignee: string | null;
  /** The people the claim is shared with, in the order shared: each holder's part is the amount
   *  times their share over 100 times their own grade's rate on its date over 100 (a SETTLED claim's
   *  parts frozen as its due times the share over 100; see sharePartsCents); its own person keeps the
   *  due less the parts. */
  shares: ClaimShare[];
  /** The grace days in force on its date for the grade its person has in force on its date (0 for
   *  none): it is overdue only once its due-by plus them is before the sheet's today. */
  grace: number;
  /** The claim's external reference, trimmed; null when it has none. Used at most once per sheet,
   *  compared without regard to case. */
  ref: string | null;
  /** The claim's tags: trimmed, lower-cased, repeats dropped, sorted and joined by commas (no
   *  spaces); null when it has none. A claim split off another carries the original's. */
  tags: string | null;
  /** The reason a VOID claim was voided with, from the sheet's list; null when none was given. */
  voidReason: string | null;
  /** The claim's comments, oldest first, each as "<user> on <YYYY-MM-DD>: <text>" (the sheet's
   *  today when it was written). */
  comments: string[];
  /** The number of the bulk settle (batch) that settled the claim or made it PENDING; null when it
   *  was settled one at a time, or never settled. */
  settleBatch: number | null;
  /** The claim's lines, in the order added, each as "<label> <qty> x <unit>"; a claim with lines has
   *  their total as its amount. */
  lines: string[];
  /** Its place in the order claims were added: a forward-only rate applies only to claims added
   *  after it was saved (see Rate.after). */
  added: number;
  /** YYYY-MM-DD: the sheet's today on which the claim last went to REVIEW; null when it never did. */
  reviewOn: string | null;
  /** YYYY-MM-DD: the sheet's today on which the claim last went to PENDING; null when it never did. */
  pendingOn: string | null;
}

/** DRAFT when added; DRAFT -> OPEN -> SETTLED, DRAFT -> DELETED (back to DRAFT on the sheet-today it
 *  was deleted; a DELETED claim counts nowhere), and DRAFT, OPEN or PENDING -> VOID. A clerk's settle
 *  above the clerk limit makes it PENDING instead; a steward approves it (SETTLED) or rejects it (OPEN).
 *  Opening a claim whose due is above the review threshold in force on its date makes it REVIEW
 *  instead (no number yet, counting in no total); a steward's review makes it OPEN, numbered then. A
 *  REVIEW claim can also be voided. */
export type ClaimStatus = 'DRAFT' | 'OPEN' | 'PENDING' | 'SETTLED' | 'VOID' | 'DELETED' | 'REVIEW';

/** The statuses claims are counted by (PENDING is listed though no claim reaches it yet; a DELETED claim counts nowhere). */
export const STATUSES: readonly ClaimStatus[] = ['DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID', 'REVIEW'];

/** How many of the given claims have each status, in STATUSES order. */
export function statusCounts(claims: Claim[]): { status: ClaimStatus; count: number }[] {
  return STATUSES.map((s) => ({ status: s, count: claims.filter((c) => c.status === s).length }));
}

/** A status change a claim's buttons ask for. */
export type ClaimAction = 'open' | 'settle' | 'void' | 'approve' | 'reject' | 'delete' | 'restore' | 'review';

/** Whether a claim is open: OPEN, or PENDING a steward's approval. */
export function isOpen(c: Claim): boolean {
  return c.status === 'OPEN' || c.status === 'PENDING';
}

/** Whether a claim counts toward claimed and due totals: only open (OPEN, PENDING) and SETTLED claims do. */
export function counts(c: Claim): boolean {
  return isOpen(c) || c.status === 'SETTLED';
}

/** Whether a claim is deferred on the sheet's today: until today reaches its deferred-until date it
 *  counts in no total, is not overdue and cannot be settled; from that day on it is like any other.
 *  While a statement binds the claim its deferral does not take effect: it waits for the binding to end. */
export function deferred(c: Claim, today: string): boolean {
  return c.deferredUntil !== null && !c.stated && today < c.deferredUntil;
}

/** A claim as typed: a blank date takes the sheet's today. */
export interface ClaimInput {
  amount: string;
  date: string;
  note: string;
  /** The number of the settled claim a correction corrects; blank for any other claim. */
  corrects: string;
  /** The claim's external reference; blank for none. */
  ref: string;
  /** The claim's tags, comma separated; blank for none. */
  tags: string;
}

/** A claim's tags, sorted; empty when it has none. */
export function tagList(c: Claim): string[] {
  return c.tags ? c.tags.split(',') : [];
}

/** Every tag ever given to a claim on the sheet, sorted. */
export function listTags(sheet: string): Promise<string[]> {
  return getJson<string[]>(`${sheetBase(sheet)}/tags`);
}

function sheetBase(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}`;
}

export function addClaim(sheet: string, personId: number, input: ClaimInput): Promise<Claim> {
  return postJson<Claim>(`${sheetBase(sheet)}/people/${personId}/claims`, input);
}

export function updateClaim(sheet: string, id: number, input: ClaimInput): Promise<Claim> {
  return postJson<Claim>(`${sheetBase(sheet)}/claims/${id}`, input);
}

/** Open a claim's editor: locks it for the signed-in user until they save or cancel it, or the
 *  sheet's today changes; refused (409) when it is not a DRAFT or another user's editor holds it
 *  (the holder in `details.lockedBy`), and (423) when its due-by is in a closed period. */
export function lockClaim(sheet: string, id: number): Promise<Claim> {
  return postJson<Claim>(`${sheetBase(sheet)}/claims/${id}/lock`, {});
}

/** Cancel a claim's editor: releases the signed-in user's lock on it. */
export function unlockClaim(sheet: string, id: number): Promise<void> {
  return postJson<void>(`${sheetBase(sheet)}/claims/${id}/unlock`, {});
}

/** The user whose editor holds a claim, from a lock refusal's body; null when it does not say. */
/** Whether a refusal (409) was for a reference another claim on the sheet already has. */
export function refTaken(body: unknown): boolean {
  const details = (body as { details?: { refTaken?: unknown } } | undefined)?.details;
  return typeof details?.refTaken === 'string';
}

export function lockedBy(body: unknown): string | null {
  const details = (body as { details?: { lockedBy?: unknown } } | undefined)?.details;
  return typeof details?.lockedBy === 'string' ? details.lockedBy : null;
}

/** Open, settle, void, approve, reject (with a reason), delete or restore a claim; the server refuses a change its
 *  status does not allow. A settle may name a date (on, YYYY-MM-DD) on or before the sheet's today: its
 *  frozen figure is then the claim's due as the sheet stood at the end of that day. */
export function changeClaimStatus(sheet: string, id: number, action: ClaimAction, reason?: string, on?: string): Promise<Claim> {
  const body: { reason?: string; on?: string } = {};
  if (reason !== undefined) body.reason = reason;
  if (on !== undefined) body.on = on;
  return postJson<Claim>(`${sheetBase(sheet)}/claims/${id}/${action}`, body);
}

/** Assign a REVIEW claim's review to a user (a steward only); the server refuses a blank user and any other status. */
export function assignReviewClaim(sheet: string, id: number, user: string): Promise<Claim> {
  return postJson<Claim>(`${sheetBase(sheet)}/claims/${id}/review-assign`, { user });
}

/** How many of the claims are in REVIEW and assigned to the user. */
export function reviewsAssignedTo(claims: Claim[], user: string): number {
  const u = user.trim();
  return claims.filter((c) => c.status === 'REVIEW' && c.reviewAssignee === u).length;
}

/** Hold an OPEN or PENDING claim, or release a held one; the server refuses any other status. */
export function holdClaim(sheet: string, id: number): Promise<Claim> {
  return postJson<Claim>(`${sheetBase(sheet)}/claims/${id}/hold`, {});
}

/** A share of a claim held by another person on the sheet: a percent with two decimals, e.g. "33.33". */
export interface ClaimShare {
  personId: number;
  name: string;
  share: string;
}

/** The holders of a claim as shown on it: <name> <share>, comma and space separated. */
export function sharesText(c: Claim): string {
  return (c.shares ?? []).map((s) => `${s.name} ${s.share}`).join(', ');
}

/** Share a claim with another person on the sheet at a share percent; the server refuses its own
 *  person, a person already holding a share, shares adding up to more than 100.00, and a SETTLED,
 *  VOID or DELETED claim. */
export function shareClaim(sheet: string, id: number, personId: number, share: string): Promise<Claim> {
  return postJson<Claim>(`${sheetBase(sheet)}/claims/${id}/share`, { personId, share });
}

/** Waive an OPEN or PENDING claim's late charge (a steward, once per claim); the server refuses any other. */
export function waiveClaim(sheet: string, id: number): Promise<Claim> {
  return postJson<Claim>(`${sheetBase(sheet)}/claims/${id}/waive`, {});
}

/** Remind an OPEN or PENDING claim (once per sheet-today); the server refuses any other. */
export function remindClaim(sheet: string, id: number): Promise<Claim> {
  return postJson<Claim>(`${sheetBase(sheet)}/claims/${id}/remind`, {});
}

/** Defer an OPEN claim until a date after the sheet's today; the server refuses any other. */
export function deferClaim(sheet: string, id: number, until: string): Promise<Claim> {
  return postJson<Claim>(`${sheetBase(sheet)}/claims/${id}/defer`, { until });
}

/** The kinds a proof may have; a proof added with none chosen is a receipt. */
export const PROOF_KINDS = ['receipt', 'photo'] as const;
export type ProofKind = (typeof PROOF_KINDS)[number];

/** Add a proof of a kind ('' for none chosen: a receipt) to a claim (not a SETTLED or VOID one, nor
 *  one whose due-by is in a closed period). */
export function addClaimProof(sheet: string, id: number, kind: ProofKind | ''): Promise<Claim> {
  return postJson<Claim>(`${sheetBase(sheet)}/claims/${id}/proof`, kind === '' ? {} : { kind });
}

/** Comment on a claim (any status); a blank comment is refused (400). */
export function addClaimComment(sheet: string, id: number, text: string): Promise<Claim> {
  return postJson<Claim>(`${sheetBase(sheet)}/claims/${id}/comment`, { text });
}

/** Add a line (a label, a whole quantity of at least 1, a unit amount with up to two decimals) to a
 *  DRAFT claim: the claim's amount becomes the total of its lines. */
export function addClaimLine(sheet: string, id: number, line: { label: string; qty: string; unit: string }): Promise<Claim> {
  return postJson<Claim>(`${sheetBase(sheet)}/claims/${id}/line`, line);
}

/** Split an amount (more than 0.00, less than the claim's) off an OPEN claim into a new OPEN claim:
 *  answers the new claim, then the original as it now is. */
export function splitClaim(sheet: string, id: number, amount: string): Promise<[Claim, Claim]> {
  return postJson<[Claim, Claim]>(`${sheetBase(sheet)}/claims/${id}/split`, { amount });
}

/** Part-settle an OPEN claim: split the amount off and settle the new claim (PENDING above the clerk limit);
 *  answers the new claim, then the original. */
export function settlePartClaim(sheet: string, id: number, amount: string): Promise<[Claim, Claim]> {
  return postJson<[Claim, Claim]>(`${sheetBase(sheet)}/claims/${id}/settle-part`, { amount });
}

/** Re-date an OPEN or PENDING claim (a steward only); its due-by stays as it was fixed. */
export function redateClaim(sheet: string, id: number, date: string): Promise<Claim> {
  return postJson<Claim>(`${sheetBase(sheet)}/claims/${id}/redate`, { date });
}

/** Set a DRAFT, OPEN or PENDING claim's due-by directly (a steward only); a holiday added later does not move it. */
export function setClaimDueBy(sheet: string, id: number, dueBy: string): Promise<Claim> {
  return postJson<Claim>(`${sheetBase(sheet)}/claims/${id}/due-by`, { dueBy });
}

/** Re-settle a SETTLED claim (a steward only): its due is frozen again at today's figure. */
export function resettleClaim(sheet: string, id: number): Promise<Claim> {
  return postJson<Claim>(`${sheetBase(sheet)}/claims/${id}/resettle`, {});
}

/** An amount of 0.00 or more with up to two decimals. */
export const AMOUNT = /^\d+(\.\d{1,2})?$/;

/** A claim's amount: up to two decimals, below zero only for a correction. */
export const CLAIM_AMOUNT = /^-?\d+(\.\d{1,2})?$/;

/** Whether a claim is a correction: its amount is below zero. */
export function correction(c: Claim): boolean {
  return cents(c.amount) < 0;
}

/** An amount in whole cents. */
export function cents(amount: string): number {
  const negative = amount.startsWith('-');
  const [whole, frac = ''] = (negative ? amount.slice(1) : amount).split('.');
  const c = Number(whole) * 100 + Number(frac.padEnd(2, '0'));
  return negative ? -c : c;
}

/** Whole cents shown with two decimals. */
export function money(c: number): string {
  const a = Math.abs(c);
  return `${c < 0 ? '-' : ''}${Math.floor(a / 100)}.${String(a % 100).padStart(2, '0')}`;
}

/** A claim's due-by (YYYY-MM-DD), fixed when the claim was created. */
export function dueBy(c: Claim): string {
  return c.dueBy;
}

/** The day a claim's lateness counts from (YYYY-MM-DD): its due-by plus its grace days. */
export function lateFrom(c: Claim): string {
  if (!c.grace) return dueBy(c);
  return new Date(Date.parse(`${dueBy(c)}T00:00:00Z`) + c.grace * 86_400_000).toISOString().slice(0, 10);
}

/** Whether a claim is overdue: it is open (OPEN or PENDING), not deferred, and its due-by plus its
 *  grace days is before the sheet's today. */
export function overdue(c: Claim, today: string): boolean {
  return isOpen(c) && !deferred(c, today) && lateFrom(c) < today;
}

/** Whether a REVIEW claim is past the review SLA: its review day plus the SLA days (null: none) is
 *  before the sheet's today. */
export function reviewLate(c: Claim, today: string, sla: number | null): boolean {
  if (c.status !== 'REVIEW' || c.reviewOn === null || sla === null) return false;
  const d = new Date(c.reviewOn + 'T00:00:00Z');
  d.setUTCDate(d.getUTCDate() + sla);
  return d.toISOString().slice(0, 10) < today;
}

/** Whether a PENDING claim is past the pending SLA: its pending day plus the SLA days (null: none)
 *  is before the sheet's today. */
export function pendingLate(c: Claim, today: string, sla: number | null): boolean {
  if (c.status !== 'PENDING' || c.pendingOn == null || sla === null) return false;
  const d = new Date(c.pendingOn + 'T00:00:00Z');
  d.setUTCDate(d.getUTCDate() + sla);
  return d.toISOString().slice(0, 10) < today;
}

/** The sum of the amounts of the claims that count (OPEN, PENDING and SETTLED), leaving out
 *  corrections (claims that correct another), in cents. */
export function claimedCents(claims: Claim[]): number {
  return claims.reduce((sum, c) => sum + (counts(c) && !c.corrects ? cents(c.amount) : 0), 0);
}


/** How a bulk open went: how many of the selected claims were opened and how many refused. */
export interface BulkOpened {
  opened: number;
  refused: number;
}

/** Open the selected claims that can be opened, numbered in list order; the rest are left as they are. */
export function bulkOpen(sheet: string, claimIds: number[]): Promise<BulkOpened> {
  return postJson<BulkOpened>(`${sheetBase(sheet)}/bulk-open`, { claimIds });
}

/** How a bulk settle went: how many of the selected claims were settled (or made PENDING) and how many refused. */
export interface BulkSettled {
  settled: number;
  refused: number;
  /** The number of the sheet's last settle batch after it; 0 when there has been none. */
  lastBatch: number;
}

/** Settle the selected claims, in list order, by the rules of settling one; the rest are left as they are. */
export function bulkSettle(sheet: string, claimIds: number[]): Promise<BulkSettled> {
  return postJson<BulkSettled>(`${sheetBase(sheet)}/bulk-settle`, { claimIds });
}

/** How a bulk reassign went: how many of the selected claims were moved and how many refused. */
export interface BulkReassigned {
  reassigned: number;
  refused: number;
}

/** Move the selected claims, in list order, to a person by the rules of moving one; the rest are left as they are. */
export function bulkReassign(sheet: string, claimIds: number[], personId: number): Promise<BulkReassigned> {
  return postJson<BulkReassigned>(`${sheetBase(sheet)}/bulk-reassign`, { claimIds, personId });
}

/** How a bulk void went: how many of the selected claims were voided and how many refused. */
export interface BulkVoided {
  voided: number;
  refused: number;
}

/** Voids the selected claims in list order, each by the rules of voiding one claim, with the reason given. */
export function bulkVoid(sheet: string, claimIds: number[], reason: string): Promise<BulkVoided> {
  return postJson<BulkVoided>(`${sheetBase(sheet)}/bulk-void`, { claimIds, reason });
}

/** How a bulk re-date went: how many of the selected claims were re-dated and how many refused. */
export interface BulkRedated {
  redated: number;
  refused: number;
}

/** Re-date the selected claims, in list order, by the rules of re-dating one (blank date: the sheet's today); the rest are left as they are. */
export function bulkRedate(sheet: string, claimIds: number[], date: string): Promise<BulkRedated> {
  return postJson<BulkRedated>(`${sheetBase(sheet)}/bulk-redate`, { claimIds, date });
}

/** How a paste went: how many claims it added, how many DRAFTs it updated, and how many lines went through. */
export interface Pasted {
  added: number;
  updated: number;
  done: number;
}

/** Add and open a claim per line of name,amount,date,note (a line matching a DRAFT updates and opens it); refused whole if any line fails. */
export function pasteClaims(sheet: string, text: string): Promise<Pasted> {
  return postJson<Pasted>(`${sheetBase(sheet)}/paste-claims`, { text });
}
