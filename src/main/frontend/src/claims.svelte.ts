// The claims on the active sheet, newest first. Re-read from the store whenever a sheet is loaded.
import { getJson, postJson, putJson } from './api/http';
import { people, gradeOn } from './people.svelte';
import { graceDays, pendingSla, reviewSla, type ProofKind } from './settings.svelte';
import { session, shownToday } from './session.svelte';

export type ClaimStatus = 'DRAFT' | 'OPEN' | 'PENDING' | 'SETTLED' | 'VOID' | 'DELETED' | 'REVIEW';
export type Claim = { id: number; personId: number; amount: string; date: string; note: string; status: ClaimStatus;
  /** Given when the claim is opened and kept once voided; null for a draft. A sheet-wide number ("3"),
   *  or, under period numbering, a number within its period ("P1-2", or "X-1" for no period). */
  number: string | null;
  /** The due fixed when the claim was settled; null when not settled, or settled with no rate (stays n/a while SETTLED). */
  settledDue: string | null;
  /** The user who opened the claim; null when never opened. That user cannot settle it. */
  openedBy: string | null;
  /** Whether the claim is bound to the figure it had at its person's last statement. */
  stated: boolean;
  /** That bound figure as it was shown, late charge and floor included; null when not stated, or stated with no figure (stays live). */
  statedDue: string | null;
  /** Whether that statement bound it to n/a (the rate that would apply had ended): its due stays
   *  n/a while stated, even once a later rate is set. */
  statedNa: boolean;
  /** A correction (a negative amount): the number of the settled claim of the same person it corrects; null otherwise. */
  corrects: string | null;
  /** The date it is due by (yyyy-mm-dd): fixed when the claim was created, from its date and the terms
   *  in force on the day it was created (the sheet's today then); later changes to the terms or its date leave it. */
  dueBy: string;
  /** Its status log, oldest first: one line per status it has had, with who made the change, the
   *  sheet's today then and its due as computed then (null: n/a). */
  log: ClaimLogLine[];
  /** The date an OPEN claim was deferred until (yyyy-mm-dd); null when it never was, or its status
   *  has changed since other than to VOID, which keeps it. It is deferred while that date is after the sheet's today (see deferred). */
  deferredUntil: string | null;
  /** Its proofs count, raised by one at a time while DRAFT, OPEN or PENDING. A claim whose due is
   *  above the proof threshold in force on its date cannot be settled or approved while it is 0. */
  proofs: number;
  /** The number of the claim this one was split off; null for any other claim (the original included). */
  splitFrom: string | null;
  /** The user whose open editor locks the claim for everyone else; null when none does. Released
   *  by a save or a cancel of that editor, or a change of the sheet's today. */
  lockedBy: string | null;
  /** Whether it was added while its due-by fell inside a soft-closed period (a late entry). */
  lateEntry: boolean;
  /** The last sheet-today a reminder was written for it (yyyy-mm-dd); null when it never was. */
  reminded: string | null;
  /** Its external reference (unique on the sheet, without regard to case); null when it has none. */
  ref: string | null;
  /** Its tags: trimmed, lower-cased, repeats dropped, sorted (empty when none). A split carries the original's. */
  tags: string[];
  /** The reason it was voided with, from the sheet's void reasons; null when none was given or it is not VOID. */
  voidReason: string | null;
  /** Its comments, oldest first: each with who wrote it and the sheet's today then. */
  comments: ClaimComment[];
  /** The number of the bulk settle (batch) that settled it; null when it was not settled by one. */
  batch: number | null;
  /** Its lines, in the order they were added; a DRAFT gains them one at a time. A claim with
   *  lines has for its amount their quantities times their unit amounts, added up. */
  lines: ClaimLine[];
  /** The sequence number it took when it was added: a forward-only rate applies to it only when that
   *  rate was saved before it (see rates.svelte.ts). */
  added: number;
  /** Its review day: the sheet's today when it last went to REVIEW (yyyy-mm-dd); null when it never did. */
  reviewOn: string | null;
  /** The sheet's today when it last went to PENDING; null when it never did. */
  pendingOn: string | null;
  /** Whether a steward waived its late charge: it bears none from then on, whatever its overdue state. */
  waived: boolean;
  /** How many of its proofs are photos; the rest are receipts. */
  proofPhotos: number;
  /** Whether the claim itself is on hold. A held claim still counts in every total. */
  held: boolean;
  /** Its shares held by other people of the sheet, in the order they were added: each holder's
   *  due-total takes the claim's due times their share / 100 (rounded half to even), and the claim's
   *  own person's keeps the rest (see sharePartCents). */
  shares: ClaimShare[];
  /** The user a steward assigned its review to; null when never assigned. */
  reviewAssigned: string | null };
export type ClaimShare = { personId: number; name: string; share: string };

/** A claim's holders as shown: "<name> <share>", comma and space separated. */
export function sharesText(c: Claim): string {
  return c.shares.map((s) => `${s.name} ${s.share}`).join(', ');
}

/** A holder's part of a due in cents: the due times the share (two decimals) / 100, rounded half to even. */
export function sharePartCents(dueCents: number, share: string): number {
  const v = dueCents * cents(share); // in units of 1/10000 cent
  const q = Math.floor(v / 10_000);
  const r = v - q * 10_000;
  return r > 5_000 || (r === 5_000 && q % 2 !== 0) ? q + 1 : q;
}

/**
 * A claim's due in cents split among its own person and its holders: who takes how much of it. The
 * own person takes the due less the holders' parts.
 */
export function sharedParts(c: Claim, dueCents: number): { personId: number; cents: number }[] {
  const holders = c.shares.map((s) => ({ personId: s.personId, cents: sharePartCents(dueCents, s.share) }));
  const own = dueCents - holders.reduce((a, h) => a + h.cents, 0);
  return [{ personId: c.personId, cents: own }, ...holders];
}
export type ClaimLine = { label: string; qty: number; unit: string };

/** A line as shown: "<label> <qty> x <unit>". */
export function lineText(l: ClaimLine): string {
  return `${l.label} ${l.qty} x ${l.unit}`;
}
export type ClaimComment = { by: string; on: string; text: string };

/** A comment as shown: "<user> on <date>: <text>". */
export function commentText(m: ClaimComment): string {
  return `${m.by} on ${m.on}: ${m.text}`;
}
export type ClaimLogLine = { status: ClaimStatus; by: string; on: string | null; due: string | null };

/** A status log line as shown: "<STATUS> by <user> on <date> due=<due>". */
export function logText(l: ClaimLogLine): string {
  return `${l.status} by ${l.by} on ${l.on ?? ''} due=${l.due ?? 'n/a'}`;
}
export type ClaimAction = 'open' | 'settle' | 'approve' | 'reject' | 'review' | 'void' | 'delete' | 'restore';

/** The statuses each action may start from: DRAFT -> OPEN -> SETTLED (a clerk's settle above the
 *  clerk limit goes PENDING, which a steward approves to SETTLED or rejects back to OPEN), and
 *  DRAFT, OPEN, PENDING or SETTLED -> VOID (a SETTLED claim only by a steward, within 7 days of its
 *  settlement; the server decides). A DRAFT claim can be deleted (DELETED counts nowhere) and restored
 *  to DRAFT on the sheet's today it was deleted (the server decides the day). A claim whose due is above
 *  the review threshold goes to REVIEW when opened; a steward's review makes it OPEN (the server decides
 *  both). A REVIEW claim counts in no total and can only be reviewed or voided. */
const ALLOWED_FROM: Record<ClaimAction, ClaimStatus[]> = {
  open: ['DRAFT'],
  settle: ['OPEN'],
  approve: ['PENDING'],
  reject: ['PENDING'],
  review: ['REVIEW'],
  void: ['DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'REVIEW'],
  delete: ['DRAFT'],
  restore: ['DELETED'],
};

/** Whether a claim is open for the totals: OPEN, or PENDING a steward's approval. */
export function isOpen(c: Claim): boolean {
  return c.status === 'OPEN' || c.status === 'PENDING';
}

/** Whether a claim's deferral can take effect: it is OPEN, PENDING or SETTLED and no statement binds
 *  it. A bound claim deferred stays in the totals and counts and can be settled; its deferral takes
 *  effect once the binding ends (the statement is cancelled, or the next one leaves it unbound). */
function deferrable(c: Claim): boolean {
  return (c.status === 'OPEN' || c.status === 'PENDING' || c.status === 'SETTLED') && !c.stated
    && c.deferredUntil !== null;
}

/** Deferred: unbound with a deferred-until date after the sheet's today (see deferrable). Until today
 *  reaches that date it counts in no total, is not overdue, cannot be settled and no statement binds it. */
export function deferred(c: Claim): boolean {
  return deferrable(c) && shownToday() !== null && c.deferredUntil! > shownToday()!;
}

/** Deferred on the sheet's real today (not a preview date): what decides whether a change to the
 *  claim is allowed, since every change uses the real today. */
export function deferredNow(c: Claim): boolean {
  return deferrable(c) && session.today !== null && c.deferredUntil! > session.today;
}

/** Shown as deferred on its row: deferred now, or voided while deferred (VOID keeps the date it was
 *  deferred until) with that date still after the sheet's today. */
export function shownDeferred(c: Claim): boolean {
  return deferred(c) || (c.status === 'VOID' && c.deferredUntil !== null && shownToday() !== null
    && c.deferredUntil > shownToday());
}

export function actionAllowed(c: Claim, action: ClaimAction): boolean {
  return ALLOWED_FROM[action].includes(c.status);
}

/** Only OPEN, PENDING and SETTLED claims count toward claimed, due-total and every total; a deferred
 *  claim does not, nor does an OPEN or PENDING claim of a person whose retirement date the sheet's
 *  today has reached, unless a statement binds it. A hold (on the claim or its person) leaves nothing
 *  out of any total: it acts only on pool cuts. */
export function counts(c: Claim): boolean {
  if (deferred(c)) return false;
  if (c.status === 'SETTLED') return true;
  const p = people.list.find((x) => x.id === c.personId);
  if (c.status === 'PENDING') return c.stated || p === undefined || !retiredReached(p);
  if (c.status !== 'OPEN' || deferred(c)) return false;
  if (c.stated) return true;
  return p === undefined || !retiredReached(p);
}
/** Whether the sheet's today has reached the person's retirement date (on or after it). */
function retiredReached(p: { retiredFrom: string | null }): boolean {
  return p.retiredFrom !== null && shownToday() !== null && shownToday() >= p.retiredFrom;
}
/** The status a claim had at the end of a day (yyyy-mm-dd), as its status log records it: its last
 *  line made on or before that day (a line with no date counts as before it); null when the claim
 *  was added after it. */
export function statusAt(c: Claim, day: string): ClaimStatus | null {
  let status: ClaimStatus | null = null;
  for (const l of c.log) {
    if (l.on === null || l.on <= day) status = l.status;
  }
  return status;
}

/** Whether a claim counts toward a period ending on `day`: by the status it had at the end of that
 *  day (OPEN, PENDING or SETTLED), left out when deferred now, or when it was OPEN or PENDING then, is
 *  OPEN or PENDING now, no statement binds it and the sheet's today has reached its person's retirement
 *  date, as the live rules say. A hold leaves nothing out. */
export function countsAt(c: Claim, day: string): boolean {
  const status = statusAt(c, day);
  if (status === 'SETTLED') return !deferred(c);
  if ((status !== 'OPEN' && status !== 'PENDING') || deferred(c)) return false;
  if (c.stated || (c.status !== 'OPEN' && c.status !== 'PENDING')) return true;
  const p = people.list.find((x) => x.id === c.personId);
  // a retirement leaves out a claim that is OPEN or PENDING now (as the live rules say)
  return p === undefined || !retiredReached(p);
}
/** A claim's due-by (yyyy-mm-dd), fixed when it was created. */
export function dueBy(c: Claim): string {
  return c.dueBy;
}

/** The date a claim's lateness counts from: its due-by plus the grace days of its person's grade in
 *  force on the claim's date (by the grace in force on that date); its due-by with none. */
export function lateFrom(c: Claim): string {
  const p = people.list.find((x) => x.id === c.personId);
  const days = p === undefined ? 0 : graceDays(gradeOn(p.grades, c.date), c.date);
  if (days === 0) return dueBy(c);
  return new Date(Date.parse(`${dueBy(c)}T00:00:00Z`) + days * 86_400_000).toISOString().slice(0, 10);
}

/** Review-late: REVIEW with its review day plus the sheet's review SLA days before the sheet's today
 *  (never with no SLA). */
export function reviewLate(c: Claim): boolean {
  const sla = reviewSla();
  if (c.status !== 'REVIEW' || sla === null || c.reviewOn === null || shownToday() === null) return false;
  const until = new Date(Date.parse(`${c.reviewOn}T00:00:00Z`) + sla * 86_400_000).toISOString().slice(0, 10);
  return until < shownToday();
}

/** Pending-late: PENDING with its pending day plus the sheet's pending SLA days before the sheet's today
 *  (never with no SLA). */
export function pendingLate(c: Claim): boolean {
  const sla = pendingSla();
  const today = shownToday();
  if (c.status !== 'PENDING' || sla === null || c.pendingOn === null || today === null) return false;
  const until = new Date(Date.parse(`${c.pendingOn}T00:00:00Z`) + sla * 86_400_000).toISOString().slice(0, 10);
  return until < today;
}

/** How many of the sheet's claims are pending-late. */
export function pendingLateCount(): number {
  return claims.list.filter(pendingLate).length;
}

/** How many of the sheet's claims are review-late. */
export function reviewLateCount(): number {
  return claims.list.filter(reviewLate).length;
}

/** Overdue: OPEN (not deferred) or PENDING with its due-by (plus its grade's grace) before the sheet's today. */
export function overdue(c: Claim): boolean {
  return isOpen(c) && !deferred(c) && shownToday() !== null && lateFrom(c) < shownToday();
}
/** corrects: the number of the settled claim a correction corrects, or blank for an ordinary claim. */
/** tags: comma separated text. */
export type ClaimInput = { amount: string; date: string; note: string; corrects: string; ref: string; tags: string };

export const claims = $state<{ sheet: string | null; list: Claim[] }>({ sheet: null, list: [] });

/** Every tag ever used on the active sheet (as the store keeps them), sorted. */
export const sheetTags = $state<{ list: string[] }>({ list: [] });

/** A claim's tags as shown: comma and space separated. */
export function tagsText(c: Claim): string {
  return c.tags.join(', ');
}

/** Note tags just given to a claim or a person as used on the sheet. */
export function keepSheetTags(tags: string[]): void {
  const fresh = tags.filter((t) => !sheetTags.list.includes(t));
  if (fresh.length > 0) sheetTags.list = [...sheetTags.list, ...fresh].sort();
}

function keepTags(c: Claim): void {
  keepSheetTags(c.tags);
}

function sheetBase(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}`;
}

/** An amount as entered: a number with up to two decimals; below zero it is a correction. */
export function validAmount(text: string): boolean {
  return /^-?\d+(\.\d{1,2})?$/.test(text.trim());
}

/** Whether an amount as entered is a correction: below zero. */
export function isCorrection(amount: string): boolean {
  return validAmount(amount) && cents(amount.trim()) < 0;
}

/** An amount's value in cents, so sums carry no floating-point error. */
export function cents(amount: string): number {
  const negative = amount.startsWith('-');
  const [whole, frac = ''] = (negative ? amount.slice(1) : amount).split('.');
  const c = Number(whole) * 100 + Number(frac.padEnd(2, '0'));
  return negative ? -c : c;
}

/** Cents shown with two decimals (a leading minus below zero). */
export function money(c: number): string {
  const a = Math.abs(c);
  return `${c < 0 ? '-' : ''}${Math.floor(a / 100)}.${String(a % 100).padStart(2, '0')}`;
}

export function claimsOf(personId: number): Claim[] {
  return claims.list.filter((c) => c.personId === personId);
}

/** Whether a claim adds to claimed: it counts and is not a correction of another claim. */
export function countsClaimed(c: Claim): boolean {
  return counts(c) && (c.corrects ?? '') === '';
}

/** A person's claimed: the amounts of their claims that count, leaving out corrections. */
export function claimedCents(personId: number): number {
  return claimsOf(personId).reduce((sum, c) => sum + (countsClaimed(c) ? cents(c.amount) : 0), 0);
}

export async function loadClaims(sheet: string): Promise<void> {
  claims.sheet = sheet;
  claims.list = [];
  claimSelection.ids = [];
  sheetTags.list = [];
  const [list, tags] = await Promise.all([
    getJson<Claim[]>(`${sheetBase(sheet)}/claims`),
    getJson<string[]>(`${sheetBase(sheet)}/tags`),
  ]);
  if (claims.sheet === sheet) {
    claims.list = list;
    sheetTags.list = tags;
  }
}

/** Re-reads the sheet's claims in place (keeping the selection), after a change the server applied to many of them. */
export async function refreshClaims(sheet: string): Promise<void> {
  const list = await getJson<Claim[]>(`${sheetBase(sheet)}/claims`);
  if (claims.sheet === sheet) claims.list = list;
}

export async function addClaim(sheet: string, personId: number, input: ClaimInput): Promise<void> {
  addLoadedClaim(sheet, await postJson<Claim>(`${sheetBase(sheet)}/people/${personId}/claims`, input));
}

/** Show a claim the store has just added (newest first), unless it is already shown. */
export function addLoadedClaim(sheet: string, c: Claim): void {
  if (claims.sheet === sheet && !claims.list.some((x) => x.id === c.id)) {
    claims.list.unshift(c);
    keepTags(c);
  }
}

export async function updateClaim(sheet: string, id: number, input: ClaimInput): Promise<void> {
  const c = await putJson<Claim>(`${sheetBase(sheet)}/claims/${id}`, input);
  if (claims.sheet !== sheet) return;
  keepTags(c);
  const i = claims.list.findIndex((x) => x.id === c.id);
  if (i >= 0) claims.list[i] = c;
}

/** Opens a claim's editor in the store: locks the claim for every other user (refused when it
 *  cannot be edited, or another user's editor holds it). */
export async function lockClaim(sheet: string, id: number): Promise<Claim> {
  const c = await postJson<Claim>(`${sheetBase(sheet)}/claims/${id}/lock`, {});
  if (claims.sheet === sheet) {
    claims.list = claims.list.map((x) =>
      x.id === c.id ? c : x.personId === c.personId && x.lockedBy === c.lockedBy ? { ...x, lockedBy: null } : x);
  }
  return c;
}

/** Cancels a claim's editor: releases this user's lock on it. */
export async function unlockClaim(sheet: string, id: number): Promise<void> {
  const c = await postJson<Claim>(`${sheetBase(sheet)}/claims/${id}/unlock`, {});
  if (claims.sheet !== sheet) return;
  const i = claims.list.findIndex((x) => x.id === c.id);
  if (i >= 0) claims.list[i] = c;
}

/** A change of the sheet's today ends every claim's lock. */
export function releaseLocks(sheet: string): void {
  if (claims.sheet !== sheet) return;
  for (const c of claims.list) c.lockedBy = null;
}

/** Replace a person's claims with the list the store now holds for them (newest first). */
export function replacePersonClaims(sheet: string, personId: number, list: Claim[]): void {
  if (claims.sheet !== sheet) return;
  const byId = new Map(list.map((c) => [c.id, c]));
  claims.list = claims.list.map((c) => byId.get(c.id) ?? c);
}

/** Changes a claim's status; reason is what a reject gives, or the void reason chosen; on is the
 *  date a settle is as of (blank or absent: as the claim stands now). */
export async function changeClaimStatus(sheet: string, id: number, action: ClaimAction, reason?: string, on?: string): Promise<void> {
  const body: { reason?: string; on?: string } = {};
  if (reason !== undefined) body.reason = reason;
  if (on !== undefined && on !== '') body.on = on;
  const c = await postJson<Claim>(`${sheetBase(sheet)}/claims/${id}/${action}`, body);
  if (claims.sheet !== sheet) return;
  const i = claims.list.findIndex((x) => x.id === c.id);
  if (i >= 0) claims.list[i] = c;
}

/** Defers an OPEN claim until a date after the sheet's today; the store answers with it as it is now. */
export async function deferClaim(sheet: string, id: number, until: string): Promise<void> {
  const c = await postJson<Claim>(`${sheetBase(sheet)}/claims/${id}/defer`, { until });
  if (claims.sheet !== sheet) return;
  const i = claims.list.findIndex((x) => x.id === c.id);
  if (i >= 0) claims.list[i] = c;
}

/** Re-dates an OPEN or PENDING claim (a steward only); the store answers with it as it is now. */
export async function redateClaim(sheet: string, id: number, date: string): Promise<void> {
  const c = await postJson<Claim>(`${sheetBase(sheet)}/claims/${id}/redate`, { date });
  if (claims.sheet !== sheet) return;
  const i = claims.list.findIndex((x) => x.id === c.id);
  if (i >= 0) claims.list[i] = c;
}

/** Sets a DRAFT, OPEN or PENDING claim's due-by (a steward only); the store answers with it as it is now. */
export async function setClaimDueBy(sheet: string, id: number, dueBy: string): Promise<void> {
  const c = await postJson<Claim>(`${sheetBase(sheet)}/claims/${id}/due-by`, { dueBy });
  if (claims.sheet !== sheet) return;
  const i = claims.list.findIndex((x) => x.id === c.id);
  if (i >= 0) claims.list[i] = c;
}

/** Reminds an OPEN or PENDING claim (once per sheet-today); the store answers with it as it is now. */
export async function remindClaim(sheet: string, id: number): Promise<void> {
  const c = await postJson<Claim>(`${sheetBase(sheet)}/claims/${id}/remind`, {});
  if (claims.sheet !== sheet) return;
  const i = claims.list.findIndex((x) => x.id === c.id);
  if (i >= 0) claims.list[i] = c;
}

/** Waives an OPEN or PENDING claim's late charge (a steward only, once); the store answers with it as it is now. */
export async function waiveClaim(sheet: string, id: number): Promise<void> {
  const c = await postJson<Claim>(`${sheetBase(sheet)}/claims/${id}/waive`, {});
  if (claims.sheet !== sheet) return;
  const i = claims.list.findIndex((x) => x.id === c.id);
  if (i >= 0) claims.list[i] = c;
}

/** Assigns a REVIEW claim's review to a user (a steward only); the store answers with the claim as it is now. */
export async function assignClaimReview(sheet: string, id: number, user: string): Promise<void> {
  const c = await postJson<Claim>(`${sheetBase(sheet)}/claims/${id}/assign-review`, { user });
  if (claims.sheet !== sheet) return;
  const i = claims.list.findIndex((x) => x.id === c.id);
  if (i >= 0) claims.list[i] = c;
}

/** Hold an OPEN or PENDING claim, or release a held one. */
export async function holdClaim(sheet: string, id: number): Promise<void> {
  const c = await postJson<Claim>(`${sheetBase(sheet)}/claims/${id}/hold`, {});
  if (claims.sheet !== sheet) return;
  const i = claims.list.findIndex((x) => x.id === c.id);
  if (i >= 0) claims.list[i] = c;
}

/** Shares a claim with another person of the sheet; the store answers with the claim as it is now. */
export async function shareClaim(sheet: string, id: number, personId: number, share: string): Promise<void> {
  const c = await postJson<Claim>(`${sheetBase(sheet)}/claims/${id}/shares`, { personId: String(personId), share });
  if (claims.sheet !== sheet) return;
  const i = claims.list.findIndex((x) => x.id === c.id);
  if (i >= 0) claims.list[i] = c;
}

/** A claim's timeline: the sheet's audit lines about it, newest first, as the file holds them. */
export function claimTimeline(sheet: string, id: number): Promise<string[]> {
  return getJson<string[]>(`${sheetBase(sheet)}/claims/${id}/timeline`);
}

/** Adds a comment to a claim; the store answers with it as it is now. */
export async function addClaimComment(sheet: string, id: number, text: string): Promise<void> {
  const c = await postJson<Claim>(`${sheetBase(sheet)}/claims/${id}/comments`, { text });
  if (claims.sheet !== sheet) return;
  const i = claims.list.findIndex((x) => x.id === c.id);
  if (i >= 0) claims.list[i] = c;
}

/** Adds a line to a DRAFT claim; the store answers with it as it is now (its amount their total). */
export async function addClaimLine(sheet: string, id: number, line: { label: string; qty: string; unit: string }): Promise<void> {
  const c = await postJson<Claim>(`${sheetBase(sheet)}/claims/${id}/lines`, line);
  if (claims.sheet !== sheet) return;
  const i = claims.list.findIndex((x) => x.id === c.id);
  if (i >= 0) claims.list[i] = c;
}

/** Raises a claim's proofs count by one, with a proof of a kind (none chosen: a receipt, and the
 *  audit names no kind); the store answers with it as it is now. */
export async function addClaimProof(sheet: string, id: number, kind: ProofKind | ''): Promise<void> {
  const c = await postJson<Claim>(`${sheetBase(sheet)}/claims/${id}/proof`, kind === '' ? {} : { kind });
  if (claims.sheet !== sheet) return;
  const i = claims.list.findIndex((x) => x.id === c.id);
  if (i >= 0) claims.list[i] = c;
}

/** Re-settles a SETTLED claim (a steward only): the store freezes it again at the figure it would
 *  have today as an open claim bound by no statement, and answers with it as it is now. */
export async function resettleClaim(sheet: string, id: number): Promise<void> {
  const c = await postJson<Claim>(`${sheetBase(sheet)}/claims/${id}/resettle`, {});
  if (claims.sheet !== sheet) return;
  const i = claims.list.findIndex((x) => x.id === c.id);
  if (i >= 0) claims.list[i] = c;
}

/** Splits an amount off an OPEN claim: the store answers with the original as it is now (keeping
 *  the rest, no longer stated) and the new OPEN claim, which is listed as its person's newest. */
export async function splitClaim(sheet: string, id: number, amount: string): Promise<void> {
  const r = await postJson<{ original: Claim; split: Claim }>(`${sheetBase(sheet)}/claims/${id}/split`, { amount });
  if (claims.sheet !== sheet) return;
  const i = claims.list.findIndex((x) => x.id === r.original.id);
  if (i >= 0) claims.list[i] = r.original;
  addLoadedClaim(sheet, r.split);
}

/** Part-settles an OPEN claim: the amount is split off as splitClaim does and the new claim settled
 *  at once (PENDING when the clerk limit says so); the store answers with the original as it is now
 *  and the new claim, which is listed as its person's newest. */
export async function settlePartClaim(sheet: string, id: number, amount: string): Promise<void> {
  const r = await postJson<{ original: Claim; split: Claim }>(`${sheetBase(sheet)}/claims/${id}/settle-part`, { amount });
  if (claims.sheet !== sheet) return;
  const i = claims.list.findIndex((x) => x.id === r.original.id);
  if (i >= 0) claims.list[i] = r.original;
  addLoadedClaim(sheet, r.split);
}

/** Moves a claim to another person: the store answers with it as it is now, listed as its new
 *  person's newest claim. */
export async function reassignClaim(sheet: string, id: number, personId: number): Promise<void> {
  const c = await postJson<Claim>(`${sheetBase(sheet)}/claims/${id}/reassign`, { personId });
  if (claims.sheet !== sheet) return;
  claims.list = [c, ...claims.list.filter((x) => x.id !== c.id)];
}

/** Whether a claim may be moved to another person: DRAFT, OPEN or PENDING. */
export function reassignable(c: Claim): boolean {
  return c.status === 'DRAFT' || c.status === 'OPEN' || c.status === 'PENDING';
}

/** The claims ticked for a bulk action, by id. */
export const claimSelection = $state<{ ids: number[] }>({ ids: [] });

export function toggleSelected(id: number, on: boolean): void {
  const rest = claimSelection.ids.filter((x) => x !== id);
  claimSelection.ids = on ? [...rest, id] : rest;
}

/** Open the given claims together: the store opens each it can, in list order, and refuses the rest. */
export async function bulkOpenClaims(sheet: string, ids: number[]): Promise<{ opened: number; refused: number }> {
  const r = await postJson<{ opened: number; refused: number; claims: Claim[] }>(`${sheetBase(sheet)}/claims/open`, { ids });
  if (claims.sheet === sheet) {
    for (const c of r.claims) {
      const i = claims.list.findIndex((x) => x.id === c.id);
      if (i >= 0) claims.list[i] = c;
    }
  }
  return { opened: r.opened, refused: r.refused };
}

/** Settle the given claims together: the store settles each it can, in list order, by the rules of
 *  settling one claim (a claim left PENDING counts as settled), and refuses the rest. */
export async function bulkSettleClaims(sheet: string, ids: number[]): Promise<{ settled: number; refused: number }> {
  const r = await postJson<{ settled: number; refused: number; claims: Claim[]; batch: number | null }>(`${sheetBase(sheet)}/claims/settle`, { ids });
  if (session.sheet === sheet) session.lastBatch = r.batch;
  if (claims.sheet === sheet) {
    for (const c of r.claims) {
      const i = claims.list.findIndex((x) => x.id === c.id);
      if (i >= 0) claims.list[i] = c;
    }
  }
  return { settled: r.settled, refused: r.refused };
}

/** Move the given claims to a person together: the store moves each it can, in list order, by the
 *  rules of moving one claim, and refuses the rest. Each moved claim is listed as its person's newest. */
export async function bulkReassignClaims(sheet: string, ids: number[], personId: number): Promise<{ reassigned: number; refused: number }> {
  const r = await postJson<{ reassigned: number; refused: number; claims: Claim[] }>(`${sheetBase(sheet)}/claims/reassign`, { ids, personId });
  if (claims.sheet === sheet && r.claims.length > 0) {
    const moved = new Set(r.claims.map((c) => c.id));
    claims.list = [...[...r.claims].reverse(), ...claims.list.filter((x) => !moved.has(x.id))];
  }
  return { reassigned: r.reassigned, refused: r.refused };
}

/** Re-date the given claims together: the store re-dates each it can, in list order, by the rules
 *  of re-dating one claim, and refuses the rest. */
export async function bulkRedateClaims(sheet: string, ids: number[], date: string): Promise<{ redated: number; refused: number }> {
  const r = await postJson<{ redated: number; refused: number; claims: Claim[] }>(`${sheetBase(sheet)}/claims/redate`, { ids, date });
  if (claims.sheet === sheet) {
    for (const c of r.claims) {
      const i = claims.list.findIndex((x) => x.id === c.id);
      if (i >= 0) claims.list[i] = c;
    }
  }
  return { redated: r.redated, refused: r.refused };
}

/** Void the given claims together with a reason (from the sheet's void reasons, '' for none): the
 *  store voids each it can, in list order, by the rules of voiding one claim, and refuses the rest. */
export async function bulkVoidClaims(sheet: string, ids: number[], reason: string): Promise<{ voided: number; refused: number }> {
  const r = await postJson<{ voided: number; refused: number; claims: Claim[] }>(`${sheetBase(sheet)}/claims/void`, { ids, reason });
  if (claims.sheet === sheet) {
    for (const c of r.claims) {
      const i = claims.list.findIndex((x) => x.id === c.id);
      if (i >= 0) claims.list[i] = c;
    }
  }
  return { voided: r.voided, refused: r.refused };
}

/** Paste lines of name,amount,date,note: an OPEN claim per line, in order, for the named person on
 *  the sheet (a line matching one of their DRAFTs by date and note edits and opens it instead). All or
 *  nothing: a refused line stores nothing. */
/** Pastes claims; onAdded receives the count in the same update that lists the new claims, so the
 *  count and the rows appear together. */
export async function pasteClaims(sheet: string, text: string, onAdded: (added: number) => void): Promise<void> {
  const r = await postJson<{ added: number; claims: Claim[] }>(`${sheetBase(sheet)}/claims/paste`, { text });
  onAdded(r.added);
  for (const c of r.claims) {
    const i = claims.sheet === sheet ? claims.list.findIndex((x) => x.id === c.id) : -1;
    if (i >= 0) {
      keepTags(c);
      claims.list[i] = c;
    } else {
      addLoadedClaim(sheet, c);
    }
  }
}
