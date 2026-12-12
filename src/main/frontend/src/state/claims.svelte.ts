// The claims on the active sheet, newest first. Loaded with the sheet's people (people.svelte.ts).
import { getJson, postJson } from '../api/http';
import { people } from './people.svelte';
import { session, sheetToday } from './session.svelte';
import { settings } from './settings.svelte';

export interface Claim {
  id: number;
  personId: number;
  amount: string; // two decimals, e.g. "10.50"
  date: string; // yyyy-mm-dd
  note: string;
  status: ClaimStatus;
  /** The claim's number, given when it is opened: the sheet's next (1, 2, ...) or, under period
   *  numbering, the next within its period (P1-1, or X-1 in no period); null for a draft (and for a
   *  claim voided before voids kept their number). */
  number: string | null;
  /** The due fixed when the claim was settled (two decimals); null while its due is live — an
   *  unsettled claim, or one settled while its grade had no rate. */
  settledDue: string | null;
  /** The signed-in user who opened the claim; null for a claim never opened. */
  openedBy: string | null;
  /** Whether the person's last statement bound the claim to a figure. */
  stated: boolean;
  /** The figure the claim was bound to (two decimals); null when it had none. */
  statedDue: string | null;
  /** A correction's (negative amount's) number of the SETTLED claim it corrects; null otherwise. */
  corrects: string | null;
  /** The claim's external reference, unique on the sheet without regard to case; null when none. */
  ref: string | null;
  /** The claim's tags: trimmed, lower-cased, without repeats, sorted and comma separated (no
   *  spaces); null when none. */
  tags: string | null;
  /** The claim's due-by (yyyy-mm-dd), fixed when it was created: its date plus the terms in
   *  force on the day it was created (the sheet's today then): the person's own, else those of the
   *  grade they had that day, else the sheet's. */
  dueBy: string;
  /** The claim's status log, oldest first: one entry per status it has had. */
  log: ClaimLogEntry[];
  /** The date (yyyy-mm-dd) the claim was last deferred to; null when never deferred. The claim is
   *  deferred while this is after the sheet's today (see isDeferred). */
  deferredUntil: string | null;
  /** How many proofs the claim has. A claim whose due is above the proof threshold in force on its
   *  date cannot be settled or approved while this is 0. */
  proofs: number;
  /** How many of the claim's proofs are receipts (a proof added with no kind chosen is one). */
  proofReceipts: number;
  /** How many of the claim's proofs are photos. While the sheet has proof kinds, a claim above the
   *  proof threshold needs a proof of each listed kind before it is settled or approved. */
  proofPhotos: number;
  /** The number of the claim this one was split off; null when it was not split off one. */
  splitFrom: string | null;
  /** Whether the claim was added while its period was soft-closed. */
  lateEntry: boolean;
  /** Whether a steward waived the claim's late charge: it bears none from then on, overdue or not. */
  waived: boolean;
  /** Whether the claim is held: while OPEN or PENDING it counts in no total unless bound. */
  held: boolean;
  /** The sheet's today (yyyy-mm-dd) the claim was last reminded on; null when never reminded. */
  remindedOn: string | null;
  /** The number of the bulk settle batch that settled the claim (or put it PENDING); null when it
   *  was not settled by a batch. */
  batch: number | null;
  /** The claim's comments, oldest first. */
  comments: ClaimComment[];
  /** The claim's lines, oldest first. A claim with lines has their total as its amount. */
  lines: ClaimLine[];
  /** The other people holding a share of the claim, in the order they were given one. */
  shares: ClaimShare[];
  /** The user a steward assigned the claim's review to (kept once it leaves REVIEW); null when none. */
  reviewUser: string | null;
}

/** A share of a claim: the person holding it and their percent (two decimals). Their part is the
 *  claim's amount times the share / 100, times the rate of their own grade on the claim's date /
 *  100, rounded like the claim (0.00 with no rate); a settled claim keeps its parts frozen (its
 *  settled due times the share / 100, rounded half to even). */
export interface ClaimShare {
  personId: number;
  share: string;
}

/** A line of a claim: a label, a whole quantity (at least 1) and a unit amount (two decimals). */
export interface ClaimLine {
  label: string;
  qty: number;
  unit: string;
}

/** A line as shown on its claim: `<label> <qty> x <unit>`. */
export function lineText(l: ClaimLine): string {
  return `${l.label} ${l.qty} x ${l.unit}`;
}

/** A comment on a claim: who wrote it, the sheet's today when it was written (yyyy-mm-dd), its text. */
export interface ClaimComment {
  by: string;
  date: string;
  text: string;
}

/** A comment as shown on its claim: `<user> on <date>: <text>`. */
export function commentLine(c: ClaimComment): string {
  return `${c.by} on ${c.date}: ${c.text}`;
}

/** A line of a claim's status log: the status, who changed it, the sheet's today then (yyyy-mm-dd)
 *  and the claim's due as it was computed then (two decimals; null: n/a). */
export interface ClaimLogEntry {
  status: ClaimStatus;
  by: string;
  date: string;
  due: string | null;
}

/** A status log line as shown: `<STATUS> by <user> on <date> due=<due>`. */
export function logLine(entry: ClaimLogEntry): string {
  return `${entry.status} by ${entry.by} on ${entry.date} due=${entry.due ?? 'n/a'}`;
}

/** DRAFT → OPEN → SETTLED; a clerk's settle above the clerk limit makes it PENDING, which a steward
 *  approves (SETTLED) or rejects (back to OPEN). A DRAFT, OPEN or PENDING claim can be voided.
 *  SETTLED and VOID are final. A DRAFT can be deleted (DELETED, counted nowhere) and restored to a
 *  DRAFT on the sheet-today it was deleted. A claim whose due is above the review threshold in force
 *  on its date goes to REVIEW when opened (no number, counted in no total) until a steward reviews
 *  it (to OPEN); a REVIEW claim can be voided. */
export type ClaimStatus = 'DRAFT' | 'OPEN' | 'PENDING' | 'SETTLED' | 'VOID' | 'DELETED' | 'REVIEW';

export const STATUSES: readonly ClaimStatus[] = ['DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID', 'REVIEW'];

/** The sheet's claims counted per status, in STATUSES order: the summary and the header both show these. */
export function statusCounts(): { status: ClaimStatus; count: number }[] {
  return STATUSES.map((status) => ({
    status,
    count: claims.list.filter((c) => (c.status as string) === status).length,
  }));
}

/** Whether a REVIEW claim is review-late: the sheet has a review SLA and the claim's review day (the
 *  sheet's today when it last went to REVIEW, from its status log) plus the SLA days is before the
 *  sheet's today. Any other claim, or a sheet with no SLA, is never review-late. */
export function isReviewLate(claim: Claim): boolean {
  const sla = (settings.values['review-sla'] ?? '').trim();
  if (claim.status !== 'REVIEW' || sla === '') return false;
  let reviewDay: string | undefined;
  for (const e of claim.log) if (e.status === 'REVIEW') reviewDay = e.date;
  if (reviewDay === undefined) return false;
  const limit = new Date(Date.parse(`${reviewDay}T00:00:00Z`) + Number(sla) * 86_400_000).toISOString().slice(0, 10);
  return limit < sheetToday();
}

/** Whether a PENDING claim is pending-late: the sheet has a pending SLA and the claim's pending day
 *  (the sheet's today when it last went to PENDING, from its status log) plus the SLA days is before
 *  the sheet's today. Any other claim, or a sheet with no SLA, is never pending-late. */
export function isPendingLate(claim: Claim): boolean {
  const sla = (settings.values['pending-sla'] ?? '').trim();
  if (claim.status !== 'PENDING' || sla === '') return false;
  let pendingDay: string | undefined;
  for (const e of claim.log) if (e.status === 'PENDING') pendingDay = e.date;
  if (pendingDay === undefined) return false;
  const limit = new Date(Date.parse(`${pendingDay}T00:00:00Z`) + Number(sla) * 86_400_000).toISOString().slice(0, 10);
  return limit < sheetToday();
}

/** How many of the sheet's claims are pending-late (see isPendingLate): the summary shows it. */
export function pendingLateCount(): number {
  return claims.list.filter(isPendingLate).length;
}

/** How many of the sheet's claims are review-late (see isReviewLate): the summary shows it. */
export function reviewLateCount(): number {
  return claims.list.filter(isReviewLate).length;
}

export type ClaimAction = 'open' | 'review' | 'settle' | 'approve' | 'reject' | 'void' | 'delete' | 'restore';

/** Whether a claim counts as open: OPEN, or PENDING a steward's approval. */
export function isOpen(claim: Claim): boolean {
  return claim.status === 'OPEN' || claim.status === 'PENDING';
}

/** Whether the claim is deferred: its deferred-until date is after the sheet's today and no statement
 *  binds it (a bound claim's deferral takes effect once the binding ends). Until then it counts in no
 *  total, is not overdue and cannot be settled; from that day on it is like any other. */
export function isDeferred(claim: Claim): boolean {
  return !claim.stated && claim.deferredUntil !== null && claim.deferredUntil > sheetToday();
}

/** Whether the person's last statement binds the claim: stated (a PENDING claim included). */
export function isBound(claim: Claim): boolean {
  return claim.stated;
}

export const claims = $state({
  sheet: '',
  list: [] as Claim[],
  /** The number of the sheet's last bulk settle batch; 0 when there has been none. */
  lastBatch: 0,
  /** The claims whose editor a user holds open, by claim id: the user holding each lock. */
  locks: {} as Record<number, string>,
});

/** An amount the server accepts: up to two decimals; a negative amount is a correction. */
export const AMOUNT = /^-?(\d+(\.\d{1,2})?|\.\d{1,2})$/;

/** Whether a claim is a correction: its amount is below zero. */
export function isCorrection(claim: Claim): boolean {
  return cents(claim.amount) < 0;
}

export function fetchClaims(sheet: string): Promise<Claim[]> {
  return getJson<Claim[]>(`/api/sheets/${encodeURIComponent(sheet)}/claims`);
}

export function fetchClaimLocks(sheet: string): Promise<Record<number, string>> {
  return getJson<Record<number, string>>(`/api/sheets/${encodeURIComponent(sheet)}/claim-locks`);
}

/** Opens a claim's editor: locks the claim for every other user. Rejects when the server refuses
 *  (the claim cannot be edited, or another user holds its lock). */
export async function lockClaim(id: number): Promise<void> {
  const sheet = claims.sheet;
  await postJson(`/api/sheets/${encodeURIComponent(sheet)}/claims/${id}/lock`, {});
  if (claims.sheet === sheet) claims.locks[id] = session.user;
}

/** Closes a claim's editor: releases the user's lock on it. */
export async function unlockClaim(id: number): Promise<void> {
  const sheet = claims.sheet;
  if (claims.sheet === sheet && claims.locks[id] === session.user) delete claims.locks[id];
  await postJson(`/api/sheets/${encodeURIComponent(sheet)}/claims/${id}/unlock`, {});
}

/** Amounts in whole cents, so sums carry no floating-point drift. */
export function cents(amount: string): number {
  const negative = amount.startsWith('-');
  const [whole, frac = ''] = (negative ? amount.slice(1) : amount).split('.');
  const c = Number(whole || '0') * 100 + Number((frac + '00').slice(0, 2));
  return negative ? -c : c;
}

export function money(totalCents: number): string {
  const abs = Math.abs(totalCents);
  return `${totalCents < 0 ? '-' : ''}${Math.floor(abs / 100)}.${String(abs % 100).padStart(2, '0')}`;
}

export function claimsOf(personId: number): Claim[] {
  return claims.list.filter((c) => c.personId === personId);
}

/** How many of the person's claims have the given status: each person row shows its OPEN and SETTLED counts. */
export function personStatusCount(personId: number, status: ClaimStatus): number {
  return claims.list.filter((c) => c.personId === personId && c.status === status).length;
}

/** Whether the claim's person's retirement date is reached (the sheet's today on or after it).
 *  A hold (the claim's own or its person's) takes a claim out of no total: it only affects pool cuts. */
function retiredClaim(claim: Claim): boolean {
  const person = people.list.find((p) => p.id === claim.personId);
  if (person === undefined) return false;
  return person.retiredFrom !== null && person.retiredFrom <= sheetToday();
}

/** Only SETTLED claims, and OPEN or PENDING claims not of a person whose retirement date is reached
 *  (or bound by a statement whatever their date), count toward due-total and every due total
 *  (held claims, and claims of a held person, count like any other);
 *  a deferred claim counts in none. Claimed further leaves out corrections. */
export function counts(claim: Claim): boolean {
  if (isDeferred(claim)) return false;
  return claim.status === 'SETTLED' || (isOpen(claim) && (isBound(claim) || !retiredClaim(claim)));
}

/** How many days back from the sheet's today (today included) a claim keeps its person active. */
const ACTIVE_DAYS = 30;

/** Whether the person is active: they have an OPEN or PENDING claim that counts, dated within the
 *  ACTIVE_DAYS days up to and including the sheet's today. */
export function isActive(personId: number): boolean {
  const today = sheetToday();
  const since = new Date(Date.parse(`${today}T00:00:00Z`) - (ACTIVE_DAYS - 1) * 86_400_000)
    .toISOString()
    .slice(0, 10);
  return claimsOf(personId).some((c) => isOpen(c) && counts(c) && c.date >= since && c.date <= today);
}

/** Whether a claim's amount counts in claimed and the claimed-total: as `counts`. */
function countsClaimed(claim: Claim): boolean {
  if (isDeferred(claim)) return false;
  if (claim.status === 'SETTLED') return true;
  if (!isOpen(claim)) return false;
  if (isBound(claim)) return true;
  const person = people.list.find((p) => p.id === claim.personId);
  return !(person !== undefined && person.retiredFrom !== null && person.retiredFrom <= sheetToday());
}

/** Whether a claim adds to claimed: its amount counts and it does not correct another. */
function claimedClaim(claim: Claim): boolean {
  return countsClaimed(claim) && !isCorrection(claim);
}

/** The whole cents of a person's claimed: their counted claims, corrections left out. */
export function countedCents(personId: number): number {
  return claimsOf(personId).reduce((sum, c) => (claimedClaim(c) ? sum + cents(c.amount) : sum), 0);
}

export function claimedBy(personId: number): string {
  return money(countedCents(personId));
}

export function claimedTotal(): string {
  return money(claims.list.reduce((sum, c) => (claimedClaim(c) ? sum + cents(c.amount) : sum), 0));
}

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

/** A claim's tags, sorted. */
export function tagsOf(claim: Claim): string[] {
  return claim.tags ? claim.tags.split(',') : [];
}

/** A claim's tags as shown: sorted, comma and space separated. */
export function tagsShown(claim: Claim): string {
  return tagsOf(claim).join(', ');
}

/** Every tag ever used on the active sheet (as the store keeps them), with those of the claims
 *  loaded since. */
export const usedTags = $state({ list: [] as string[] });

export function fetchUsedTags(sheet: string): Promise<string[]> {
  return getJson<string[]>(`/api/sheets/${encodeURIComponent(sheet)}/tags`);
}

/** Keeps a saved claim's tags among the sheet's used tags. */
function keepTags(claim: Claim): void {
  for (const t of tagsOf(claim)) if (!usedTags.list.includes(t)) usedTags.list.push(t);
}

/** A person's tags, sorted. */
export function personTagsOf(person: { tags: string | null }): string[] {
  return person.tags ? person.tags.split(',') : [];
}

/** Every tag used on the sheet, sorted: those the store has kept and those on the claims and people. */
export function sheetTags(): string[] {
  const all = new Set(usedTags.list);
  for (const c of claims.list) for (const t of tagsOf(c)) all.add(t);
  for (const p of people.list) for (const t of personTagsOf(p)) all.add(t);
  return [...all].sort();
}

/** Every calendar month (yyyy-mm) that any claim on the sheet is dated in, sorted. */
export function sheetMonths(): string[] {
  return [...new Set(claims.list.map((c) => c.date.slice(0, 7)))].sort();
}

export async function addClaim(personId: number, input: ClaimInput): Promise<void> {
  const sheet = claims.sheet;
  const added = await postJson<Claim>(
    `/api/sheets/${encodeURIComponent(sheet)}/people/${personId}/claims`,
    input,
  );
  if (claims.sheet !== sheet) return;
  claims.list.unshift(added);
  keepTags(added);
}

export async function updateClaim(id: number, input: ClaimInput): Promise<void> {
  const sheet = claims.sheet;
  const saved = await postJson<Claim>(`/api/sheets/${encodeURIComponent(sheet)}/claims/${id}`, input);
  if (claims.sheet !== sheet) return;
  // A save closes the editor: the server released the lock.
  delete claims.locks[id];
  const i = claims.list.findIndex((c) => c.id === id);
  if (i >= 0) claims.list[i] = saved;
  keepTags(saved);
}

/** Changes a claim's status (a rejection carries its reason); rejects when the server refuses the
 *  change. */
/** Changes a claim's status; `reason` is a rejection's or void's reason, or a settle's as-of date
 *  (yyyy-mm-dd; blank: the sheet's today). Rejects when the server refuses. */
export async function changeClaimStatus(id: number, action: ClaimAction, reason?: string): Promise<void> {
  const sheet = claims.sheet;
  const body =
    action === 'reject' || action === 'void'
      ? { reason: reason ?? '' }
      : action === 'settle'
        ? { on: reason ?? '' }
        : {};
  const saved = await postJson<Claim>(`/api/sheets/${encodeURIComponent(sheet)}/claims/${id}/${action}`, body);
  if (claims.sheet !== sheet) return;
  const i = claims.list.findIndex((c) => c.id === id);
  if (i >= 0) claims.list[i] = saved;
}

/** Re-settles a SETTLED claim (a steward's): its due is frozen again at today's figure. Rejects
 *  when the server refuses. */
export async function resettleClaim(id: number): Promise<void> {
  const sheet = claims.sheet;
  const saved = await postJson<Claim>(`/api/sheets/${encodeURIComponent(sheet)}/claims/${id}/resettle`, {});
  if (claims.sheet !== sheet) return;
  const i = claims.list.findIndex((c) => c.id === id);
  if (i >= 0) claims.list[i] = saved;
}

/** Defers an OPEN claim until `until` (a date after the sheet's today). Rejects when the server
 *  refuses. */
export async function deferClaim(id: number, until: string): Promise<void> {
  const sheet = claims.sheet;
  const saved = await postJson<Claim>(`/api/sheets/${encodeURIComponent(sheet)}/claims/${id}/defer`, { until });
  if (claims.sheet !== sheet) return;
  const i = claims.list.findIndex((c) => c.id === id);
  if (i >= 0) claims.list[i] = saved;
}

/** Reminds an OPEN or PENDING claim, once per sheet's today: its reminded date becomes the sheet's
 *  today. Rejects when the server refuses. */
export async function remindClaim(id: number): Promise<void> {
  const sheet = claims.sheet;
  const saved = await postJson<Claim>(`/api/sheets/${encodeURIComponent(sheet)}/claims/${id}/remind`, {});
  if (claims.sheet !== sheet) return;
  const i = claims.list.findIndex((c) => c.id === id);
  if (i >= 0) claims.list[i] = saved;
}

/** Waives an OPEN or PENDING claim's late charge (a steward only, once). Rejects when the server
 *  refuses. */
export async function waiveClaim(id: number): Promise<void> {
  const sheet = claims.sheet;
  const saved = await postJson<Claim>(`/api/sheets/${encodeURIComponent(sheet)}/claims/${id}/waive`, {});
  if (claims.sheet !== sheet) return;
  const i = claims.list.findIndex((c) => c.id === id);
  if (i >= 0) claims.list[i] = saved;
}

/** Assigns a REVIEW claim's review to a user (a steward only). Rejects when the server refuses. */
export async function assignClaimReview(id: number, user: string): Promise<void> {
  const sheet = claims.sheet;
  const saved = await postJson<Claim>(`/api/sheets/${encodeURIComponent(sheet)}/claims/${id}/review-assign`, { user });
  if (claims.sheet !== sheet) return;
  const i = claims.list.findIndex((c) => c.id === id);
  if (i >= 0) claims.list[i] = saved;
}

/** How many REVIEW claims on the sheet are assigned to the user (names compared as typed, trimmed). */
export function reviewsAssignedTo(user: string): number {
  const name = user.trim();
  if (name === '') return 0;
  return claims.list.filter((c) => c.status === 'REVIEW' && c.reviewUser === name).length;
}

/** Holds an OPEN or PENDING claim, or releases it when held. Rejects when the server refuses. */
export async function holdClaim(id: number): Promise<void> {
  const sheet = claims.sheet;
  const saved = await postJson<Claim>(`/api/sheets/${encodeURIComponent(sheet)}/claims/${id}/hold`, {});
  if (claims.sheet !== sheet) return;
  const i = claims.list.findIndex((c) => c.id === id);
  if (i >= 0) claims.list[i] = saved;
}

/** Gives a person a share (a percent, two decimals) of a claim. Rejects when the server refuses. */
export async function shareClaim(id: number, personId: number, share: string): Promise<void> {
  const sheet = claims.sheet;
  const saved = await postJson<Claim>(`/api/sheets/${encodeURIComponent(sheet)}/claims/${id}/share`, {
    personId,
    share,
  });
  if (claims.sheet !== sheet) return;
  const i = claims.list.findIndex((c) => c.id === id);
  if (i >= 0) claims.list[i] = saved;
}

/** The audit lines about a claim, newest first, as the audit file holds them. */
export async function claimTimeline(id: number): Promise<string[]> {
  return getJson<string[]>(`/api/sheets/${encodeURIComponent(claims.sheet)}/claims/${id}/timeline`);
}

/** Adds a comment to a claim, kept with the signed-in user and the sheet's today. Rejects when the
 *  server refuses. */
export async function commentClaim(id: number, text: string): Promise<void> {
  const sheet = claims.sheet;
  const saved = await postJson<Claim>(`/api/sheets/${encodeURIComponent(sheet)}/claims/${id}/comment`, { text });
  if (claims.sheet !== sheet) return;
  const i = claims.list.findIndex((c) => c.id === id);
  if (i >= 0) claims.list[i] = saved;
}

/** Adds a line to a DRAFT claim: its amount becomes its lines' total. Rejects when the server refuses. */
export async function addClaimLine(id: number, line: { label: string; qty: string; unit: string }): Promise<void> {
  const sheet = claims.sheet;
  const saved = await postJson<Claim>(`/api/sheets/${encodeURIComponent(sheet)}/claims/${id}/line`, line);
  if (claims.sheet !== sheet) return;
  const i = claims.list.findIndex((c) => c.id === id);
  if (i >= 0) claims.list[i] = saved;
}

/** Re-dates an OPEN or PENDING claim (a steward's) to `date`: its due-by and any bound figure stay,
 *  so it keeps its period and its number. Rejects when the server refuses. */
export async function redateClaim(id: number, date: string): Promise<void> {
  const sheet = claims.sheet;
  const saved = await postJson<Claim>(`/api/sheets/${encodeURIComponent(sheet)}/claims/${id}/redate`, { date });
  if (claims.sheet !== sheet) return;
  const i = claims.list.findIndex((c) => c.id === id);
  if (i >= 0) claims.list[i] = saved;
}

/** Sets the due-by of a DRAFT, OPEN or PENDING claim (a steward's) directly to `dueBy`; a due-by set
 *  so stays as set when holidays are added. Rejects when the server refuses. */
export async function setClaimDueBy(id: number, dueBy: string): Promise<void> {
  const sheet = claims.sheet;
  const saved = await postJson<Claim>(`/api/sheets/${encodeURIComponent(sheet)}/claims/${id}/due-by`, { dueBy });
  if (claims.sheet !== sheet) return;
  const i = claims.list.findIndex((c) => c.id === id);
  if (i >= 0) claims.list[i] = saved;
}

/** The kinds a proof may have; a proof added with none chosen is a receipt. */
export const PROOF_KINDS = ['receipt', 'photo'] as const;
export type ProofKind = (typeof PROOF_KINDS)[number];

/** Raises a claim's proofs count by one, a proof of `kind` (none chosen: a receipt), not on a
 *  SETTLED or VOID claim, nor in a closed period. Rejects when the server refuses. */
export async function addClaimProof(id: number, kind: ProofKind | null): Promise<void> {
  const sheet = claims.sheet;
  const saved = await postJson<Claim>(`/api/sheets/${encodeURIComponent(sheet)}/claims/${id}/proof`, kind ? { kind } : {});
  if (claims.sheet !== sheet) return;
  const i = claims.list.findIndex((c) => c.id === id);
  if (i >= 0) claims.list[i] = saved;
}

/** Splits `amount` off an OPEN claim: the claim keeps the rest and a new OPEN claim with the
 *  split-off amount is listed as its person's newest. Rejects when the server refuses. */
export async function splitClaim(id: number, amount: string): Promise<void> {
  const sheet = claims.sheet;
  const result = await postJson<{ original: Claim; added: Claim }>(
    `/api/sheets/${encodeURIComponent(sheet)}/claims/${id}/split`,
    { amount },
  );
  if (claims.sheet !== sheet) return;
  const i = claims.list.findIndex((c) => c.id === id);
  if (i >= 0) claims.list[i] = result.original;
  claims.list.unshift(result.added);
}

/** Settles part of an OPEN claim: `amount` is split off as a new claim (listed as its person's
 *  newest) and settled at once by the signed-in user. Rejects when the server refuses either. */
export async function settleClaimPart(id: number, amount: string): Promise<void> {
  const sheet = claims.sheet;
  const result = await postJson<{ original: Claim; added: Claim }>(
    `/api/sheets/${encodeURIComponent(sheet)}/claims/${id}/settle-part`,
    { amount },
  );
  if (claims.sheet !== sheet) return;
  const i = claims.list.findIndex((c) => c.id === id);
  if (i >= 0) claims.list[i] = result.original;
  claims.list.unshift(result.added);
}

/** Moves a claim to another person (a steward's DRAFT, OPEN or PENDING claim); it is listed as its
 *  new person's newest claim. Rejects when the server refuses the move. */
export async function reassignClaim(id: number, personId: number): Promise<void> {
  const sheet = claims.sheet;
  const saved = await postJson<Claim>(`/api/sheets/${encodeURIComponent(sheet)}/claims/${id}/reassign`, { personId });
  if (claims.sheet !== sheet) return;
  claims.list = [saved, ...claims.list.filter((c) => c.id !== id)];
}

/** The claims ticked for a bulk action, by id. */
export const claimSelection = $state({ ids: [] as number[] });

export function setClaimSelected(id: number, selected: boolean): void {
  const has = claimSelection.ids.includes(id);
  if (selected && !has) claimSelection.ids.push(id);
  else if (!selected && has) claimSelection.ids = claimSelection.ids.filter((x) => x !== id);
}

export interface BulkOpenResult {
  opened: number;
  refused: number;
  claims: Claim[];
}

/** Opens every given claim that can be opened (the server numbers them in list order); the rest
 *  are left as they are. Puts the opened claims on the list. */
export async function bulkOpenClaims(ids: number[]): Promise<BulkOpenResult> {
  const sheet = claims.sheet;
  const result = await postJson<BulkOpenResult>(`/api/sheets/${encodeURIComponent(sheet)}/claims-bulk/open`, { ids });
  if (claims.sheet === sheet) {
    for (const saved of result.claims) {
      const i = claims.list.findIndex((c) => c.id === saved.id);
      if (i >= 0) claims.list[i] = saved;
    }
  }
  return result;
}

export interface BulkSettleResult {
  settled: number;
  refused: number;
  claims: Claim[];
}

/** Settles every given claim that can be settled, by the single settle's rules (a clerk's claim
 *  above the limit goes PENDING and counts as settled); the rest are left as they are. Puts the
 *  changed claims on the list. */
export async function bulkSettleClaims(ids: number[]): Promise<BulkSettleResult> {
  const sheet = claims.sheet;
  const result = await postJson<BulkSettleResult>(`/api/sheets/${encodeURIComponent(sheet)}/claims-bulk/settle`, { ids });
  if (claims.sheet === sheet) {
    for (const saved of result.claims) {
      const i = claims.list.findIndex((c) => c.id === saved.id);
      if (i >= 0) claims.list[i] = saved;
    }
    const batch = result.claims[0]?.batch;
    if (batch != null) claims.lastBatch = batch;
  }
  return result;
}

export interface BulkReassignResult {
  reassigned: number;
  refused: number;
  claims: Claim[];
}

/** Moves every given claim that can be moved to the person, by the single move's rules, in list
 *  order; the rest are left as they are. Each moved claim is listed as its new person's newest. */
export async function bulkReassignClaims(ids: number[], personId: number): Promise<BulkReassignResult> {
  const sheet = claims.sheet;
  const result = await postJson<BulkReassignResult>(`/api/sheets/${encodeURIComponent(sheet)}/claims-bulk/reassign`, {
    ids,
    personId,
  });
  if (claims.sheet === sheet) {
    for (const saved of result.claims) {
      claims.list = [saved, ...claims.list.filter((c) => c.id !== saved.id)];
    }
  }
  return result;
}

export interface BulkRedateResult {
  redated: number;
  refused: number;
  claims: Claim[];
}

/** Re-dates every given claim that can be re-dated to `date`, by the single re-date's rules, in
 *  list order; the rest are left as they are. Puts the re-dated claims on the list. */
export async function bulkRedateClaims(ids: number[], date: string): Promise<BulkRedateResult> {
  const sheet = claims.sheet;
  const result = await postJson<BulkRedateResult>(`/api/sheets/${encodeURIComponent(sheet)}/claims-bulk/redate`, {
    ids,
    date,
  });
  if (claims.sheet === sheet) {
    for (const saved of result.claims) {
      const i = claims.list.findIndex((c) => c.id === saved.id);
      if (i >= 0) claims.list[i] = saved;
    }
  }
  return result;
}

export interface BulkVoidResult {
  voided: number;
  refused: number;
  claims: Claim[];
}

/** Voids every given claim that can be voided, each as the single void does (with `reason`, while
 *  the sheet has void reasons), in list order; the rest are left as they are. Puts the voided
 *  claims on the list. */
export async function bulkVoidClaims(ids: number[], reason: string): Promise<BulkVoidResult> {
  const sheet = claims.sheet;
  const result = await postJson<BulkVoidResult>(`/api/sheets/${encodeURIComponent(sheet)}/claims-bulk/void`, {
    ids,
    reason,
  });
  if (claims.sheet === sheet) {
    for (const saved of result.claims) {
      const i = claims.list.findIndex((c) => c.id === saved.id);
      if (i >= 0) claims.list[i] = saved;
    }
  }
  return result;
}

export interface PasteResult {
  added: number;
  claims: Claim[];
}

/** Adds and opens a claim per pasted line (name,amount,date,note), in order — a line matching one of
 *  its person's DRAFTs updates and opens that DRAFT instead; rejects, changing nothing, when any
 *  line is refused. Puts the opened claims on the list (new ones newest first) and returns how many
 *  lines went through. */
export async function pasteClaims(text: string): Promise<number> {
  const sheet = claims.sheet;
  const result = await postJson<PasteResult>(`/api/sheets/${encodeURIComponent(sheet)}/claims-paste`, { text });
  if (claims.sheet === sheet) {
    const added: Claim[] = [];
    for (const saved of result.claims) {
      const i = claims.list.findIndex((c) => c.id === saved.id);
      if (i >= 0) claims.list[i] = saved;
      else added.push(saved);
    }
    claims.list.unshift(...added.reverse());
  }
  return result.added;
}
