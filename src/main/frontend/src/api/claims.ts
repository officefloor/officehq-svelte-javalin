import { getJson, postJson, putJson } from './http';

/** One holder of a share of a claim: the person and their share in percent (two decimals). */
export interface ClaimShare {
  personId: number;
  share: string;
}

export interface Claim {
  id: number;
  personId: number;
  /** Two decimals, e.g. "10.50". */
  amount: string;
  /** YYYY-MM-DD. */
  date: string;
  note: string;
  status: ClaimStatus;
  /**
   * The number an opened claim took: sheet-wide within its fiscal year ("FY2026-1"; numbers given before were plain, "1"), or under period numbering within its period
   * ("P2-1") or, in no period, "X-1"; null for a draft (a voided claim keeps the number it had).
   */
  number: string | null;
  /**
   * The due fixed when the claim was settled (two decimals); null when it is not settled, or its
   * grade had no rate then. Later rate changes do not alter it.
   */
  settledDue: string | null;
  /** The signed-in user who opened the claim; null if it was never opened. They may not settle it. */
  openedBy: string | null;
  /**
   * The signed-in user who last edited the claim (claim form or the row's amount entry); null if it
   * never was. Like its opener, they may not settle or approve it.
   */
  editedBy?: string | null;
  /** The number of the bulk settle batch that settled the claim (or left it PENDING); null when none did. */
  batch?: number | null;
  /** Whether the person's last statement bound this claim (it counted then). */
  stated: boolean;
  /**
   * The figure the last statement bound the claim to (two decimals); null when unbound, or bound
   * while it had none (n/a). A bound claim shows and totals this, whatever rates or grades do since.
   */
  statedDue: string | null;
  /** For a correction (a negative amount): the number of the settled claim it corrects; else null. */
  corrects: string | null;
  /** The due-by (YYYY-MM-DD): fixed when the claim was created, its date plus the terms of its person's grade then. */
  dueBy: string;
  /**
   * The claim's status log, oldest first: one line per status it has had, as
   * "<STATUS> by <user> on <date> due=<due>" (the sheet's today and the claim's due at that moment).
   */
  log: string[];
  /**
   * The date (YYYY-MM-DD) an OPEN claim was deferred until; null when it never was. While the
   * sheet's today is before it the claim is deferred (see `isDeferred`).
   */
  deferredUntil: string | null;
  /**
   * How many proofs the claim has. While it is 0, a claim whose due is above the proof threshold in
   * force on its date cannot be settled or approved.
   */
  proofs: number;
  /**
   * How many of the claim's proofs are photos; the rest are receipts (a proof added without a kind
   * chosen is a receipt).
   */
  photoProofs: number;
  /** For a claim split off another: the number of the claim it was split from; else null. */
  splitFrom: string | null;
  /**
   * The user whose open editor locks the claim for everyone else, until it is saved or cancelled or
   * the sheet's today changes; null when none does. Only the sheet's load reports it.
   */
  lockedBy?: string | null;
  /** Whether the claim was added while the period its date lies in was soft-closed. */
  lateEntry: boolean;
  /** The last sheet's today (YYYY-MM-DD) on which the claim was reminded; null when it never was. */
  reminded?: string | null;
  /** Whether a steward waived the claim's late charge: it then bears none, whatever its overdue state. */
  waived: boolean;
  /**
   * Whether the claim is held: an OPEN or PENDING claim can be held and released. A held claim still
   * counts in every total, as a held person's claims do.
   */
  held: boolean;
  /**
   * The people the claim is shared with, in the order added, each with their share in percent (two
   * decimals). Each holder's due-total takes their part of the claim's due; its own person keeps the rest.
   */
  shares: ClaimShare[];
  /** The user a steward assigned the claim's review to; null when no one. It stays once reviewed. */
  reviewAssigned: string | null;
  /** The claim's external reference (unique on the sheet regardless of case); null when none. */
  ref: string | null;
  /** The claim's tags: trimmed, lower-cased, without repeats, sorted; empty when none. */
  tags: string[];
  /**
   * A draft claim's lines, oldest first, each as "<label> <qty> x <unit>"; empty when none. With
   * lines, the claim's amount is the quantities times the unit amounts added up.
   */
  lines?: string[];
}

/**
 * DRAFT -> OPEN -> SETTLED; DRAFT or OPEN -> VOID. A clerk settling above the clerk limit leaves
 * the claim PENDING: a steward approves it (SETTLED) or rejects it (back to OPEN); it may be voided.
 * VOID is final; a steward may void a SETTLED claim within 7 days of its settlement.
 * A DRAFT may be deleted (DELETED counts nowhere, not even in the status counts); on the same
 * sheet-today it was deleted it may be restored to a DRAFT.
 * A claim due above the review threshold in force on its date goes to REVIEW (no number) when
 * opened: it counts in no total, cannot be edited, settled or split, and may be voided; a steward
 * reviews it (OPEN, numbered then).
 */
export type ClaimStatus = 'DRAFT' | 'OPEN' | 'PENDING' | 'SETTLED' | 'VOID' | 'DELETED' | 'REVIEW';

/** Every status a claim is counted by, in the order they are counted and shown (DELETED counts nowhere). */
export const CLAIM_STATUSES: readonly ClaimStatus[] = ['DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID', 'REVIEW'];

/** How many of these claims have each status; a status no claim has counts 0. */
export function countByStatus(claims: Claim[]): Map<ClaimStatus, number> {
  const by = new Map<ClaimStatus, number>(CLAIM_STATUSES.map((s) => [s, 0]));
  for (const claim of claims) by.set(claim.status, (by.get(claim.status) ?? 0) + 1);
  return by;
}

/**
 * The claim's review day (YYYY-MM-DD): the sheet's today when it last went to REVIEW, read from its
 * status log; null when it never did.
 */
export function reviewDay(claim: Claim): string | null {
  const log = claim.log ?? [];
  for (let i = log.length - 1; i >= 0; i--) {
    const m = /^REVIEW by .* on (\d{4}-\d{2}-\d{2}) due=/.exec(log[i]);
    if (m) return m[1];
  }
  return null;
}

/**
 * The claim's pending day (YYYY-MM-DD): the sheet's today when it last went to PENDING, read from
 * its status log; null when it never did.
 */
export function pendingDay(claim: Claim): string | null {
  const log = claim.log ?? [];
  for (let i = log.length - 1; i >= 0; i--) {
    const m = /^PENDING by .* on (\d{4}-\d{2}-\d{2}) due=/.exec(log[i]);
    if (m) return m[1];
  }
  return null;
}

/**
 * Whether a claim is pending-late: it is PENDING and its pending day plus the sheet's pending SLA
 * (days; blank: none, never late) is before the sheet's today.
 */
export function isPendingLate(claim: Claim, today: string, pendingSla: string): boolean {
  if (claim.status !== 'PENDING' || pendingSla.trim() === '' || today === '') return false;
  const day = pendingDay(claim);
  if (day === null) return false;
  const until = new Date(`${day}T00:00:00Z`);
  until.setUTCDate(until.getUTCDate() + Number(pendingSla));
  return until.toISOString().slice(0, 10) < today;
}

/**
 * Whether a claim is review-late: it is in REVIEW and its review day plus the sheet's review SLA
 * (days; blank: none, never late) is before the sheet's today.
 */
export function isReviewLate(claim: Claim, today: string, reviewSla: string): boolean {
  if (claim.status !== 'REVIEW' || reviewSla.trim() === '' || today === '') return false;
  const day = reviewDay(claim);
  if (day === null) return false;
  const until = new Date(`${day}T00:00:00Z`);
  until.setUTCDate(until.getUTCDate() + Number(reviewSla));
  return until.toISOString().slice(0, 10) < today;
}

export type ClaimAction = 'open' | 'review' | 'settle' | 'approve' | 'reject' | 'void' | 'delete' | 'restore';

/** Whether a claim is open: OPEN, or PENDING a steward's approval (handled as open everywhere). */
export function isOpen(claim: Claim): boolean {
  return claim.status === 'OPEN' || claim.status === 'PENDING';
}

/** Whether a claim counts toward claimed, due and the totals: only OPEN, PENDING and SETTLED do. */
export function counts(claim: Claim): boolean {
  return isOpen(claim) || claim.status === 'SETTLED';
}

/**
 * Whether a claim shows and totals the figure its last statement bound it to: a stated claim
 * (PENDING ones included).
 */
export function boundByStatement(claim: Claim): boolean {
  return claim.stated;
}

/**
 * Whether a claim is deferred on `today`: OPEN (or SETTLED while a statement bound it), not bound by
 * a statement, with a deferred-until date `today` has not reached. Until then it counts in no total,
 * is not overdue, cannot be settled and is left unbound by a statement; from that day on it is an
 * OPEN claim like any other. A bound claim's deferral takes effect only once the binding ends.
 */
export function isDeferred(claim: Claim, today: string): boolean {
  return (claim.status === 'OPEN' || claim.status === 'SETTLED') && !boundByStatement(claim)
    && claim.deferredUntil !== null && today < claim.deferredUntil;
}

export interface ClaimInput {
  amount: string;
  /** Blank takes the sheet's today. */
  date: string;
  note: string;
  /** For a correction (a negative amount): the number of the settled claim it corrects. */
  corrects: string;
  /** The external reference; blank for none. */
  ref: string;
  /** The tags, comma separated (the store trims, lower-cases and de-duplicates them); blank for none. */
  tags: string;
}

/** A claim's tags as shown: sorted, comma and space separated. */
export function formatTags(claim: Claim): string {
  return (claim.tags ?? []).join(', ');
}

/** Every tag ever used on the sheet's claims, sorted. */
export function listTags(sheetId: string): Promise<string[]> {
  return getJson<string[]>(`${sheetBase(sheetId)}/tags`);
}

function sheetBase(sheetId: string): string {
  return `/api/sheets/${encodeURIComponent(sheetId)}`;
}

/** Every claim on the sheet, newest first. */
export function listClaims(sheetId: string): Promise<Claim[]> {
  return getJson<Claim[]>(`${sheetBase(sheetId)}/claims`);
}

export function addClaim(sheetId: string, personId: number, input: ClaimInput): Promise<Claim> {
  return postJson<Claim>(`${sheetBase(sheetId)}/people/${personId}/claims`, input);
}

export function updateClaim(sheetId: string, id: number, input: ClaimInput): Promise<Claim> {
  return putJson<Claim>(`${sheetBase(sheetId)}/claims/${id}`, input);
}

/**
 * Lock a claim for its editor (the edit button): the store refuses (409) a claim that cannot be
 * edited, (423) one whose editor another user has open, and (403) a viewer.
 */
export function lockClaim(sheetId: string, id: number): Promise<Claim> {
  return postJson<Claim>(`${sheetBase(sheetId)}/claims/${id}/lock`, {});
}

/** Release the lock this user's open editor holds on a claim (the editor was cancelled). */
export function unlockClaim(sheetId: string, id: number): Promise<void> {
  return postJson<void>(`${sheetBase(sheetId)}/claims/${id}/unlock`, {});
}

/**
 * Open, settle, approve, reject or void a claim; the store refuses (409) a change its status does
 * not allow, (403) settling or approving by the user who opened the claim, and (403) approving or
 * rejecting by anyone but a steward. A reject carries its reason; a void, the reason chosen from
 * the sheet's void reasons (required while the sheet has any).
 */
export function changeClaimStatus(sheetId: string, id: number, action: ClaimAction, reason?: string): Promise<Claim> {
  return postJson<Claim>(`${sheetBase(sheetId)}/claims/${id}/${action}`, reason === undefined ? {} : { reason });
}

/**
 * Settle an OPEN claim as of a date (YYYY-MM-DD) on or before the sheet's today: its due is frozen
 * at the figure the as-of view shows for it at the end of that day. A date after today, or a claim
 * that did not exist then, is refused (400); every other refusal is a plain settle's.
 */
export function settleClaimAsOf(sheetId: string, id: number, on: string): Promise<Claim> {
  return postJson<Claim>(`${sheetBase(sheetId)}/claims/${id}/settle`, { on });
}

/**
 * Re-settle a SETTLED claim (a steward only): it is frozen again at the figure it would have today
 * as an open claim bound by no statement. The store refuses (403) anyone but a steward and (409) a
 * claim of any other status or one dated in a closed period.
 */
export function resettleClaim(sheetId: string, id: number): Promise<Claim> {
  return postJson<Claim>(`${sheetBase(sheetId)}/claims/${id}/resettle`, {});
}

/**
 * Remind an OPEN or PENDING claim on the sheet's today. The store refuses (409) a claim in any other
 * status or one already reminded on the sheet's today, and (403) a user who may change nothing.
 */
export function remindClaim(sheetId: string, id: number): Promise<Claim> {
  return postJson<Claim>(`${sheetBase(sheetId)}/claims/${id}/remind`, {});
}

/**
 * Hold (`held` true) or release an OPEN or PENDING claim. The store refuses (409) a claim in any other
 * status, or one already in that state.
 */
/**
 * Share a claim with another person on the sheet at a share percent (more than 0.00). The store
 * refuses the claim's own person, a person already holding a share, shares totalling more than
 * 100.00, and a SETTLED, VOID or DELETED claim.
 */
export function shareClaim(sheetId: string, id: number, personId: number, share: string): Promise<Claim> {
  return postJson<Claim>(`${sheetBase(sheetId)}/claims/${id}/shares`, { personId, share });
}

/**
 * Assign a REVIEW claim's review to a user. The store refuses (400) a blank user, (403) anyone but
 * a steward and (409) a claim in any other status.
 */
export function assignReview(sheetId: string, id: number, user: string): Promise<Claim> {
  return postJson<Claim>(`${sheetBase(sheetId)}/claims/${id}/review-assign`, { user });
}

export function holdClaim(sheetId: string, id: number, held: boolean): Promise<Claim> {
  return postJson<Claim>(`${sheetBase(sheetId)}/claims/${id}/hold`, { held });
}

/**
 * Waive an OPEN or PENDING claim's late charge. The store refuses (403) anyone but a steward and
 * (409) a claim in any other status or one already waived.
 */
export function waiveClaim(sheetId: string, id: number): Promise<Claim> {
  return postJson<Claim>(`${sheetBase(sheetId)}/claims/${id}/waive`, {});
}

/**
 * Defer an OPEN claim until `until` (YYYY-MM-DD), a date after the sheet's today. The store refuses
 * (409) a claim that is not OPEN or is dated in a closed period, and (400) a date not after today.
 */
export function deferClaim(sheetId: string, id: number, until: string): Promise<Claim> {
  return postJson<Claim>(`${sheetBase(sheetId)}/claims/${id}/defer`, { until });
}

/**
 * Re-date an OPEN or PENDING claim to `date` (YYYY-MM-DD). The store refuses (403) anyone but a
 * steward, (409) another status, a closed period (old or new date) or a date after the person's
 * retirement, and (400) a missing or malformed date.
 */
export function redateClaim(sheetId: string, id: number, date: string): Promise<Claim> {
  return postJson<Claim>(`${sheetBase(sheetId)}/claims/${id}/redate`, { date });
}

/**
 * Set a DRAFT, OPEN or PENDING claim's due-by directly to `dueBy` (YYYY-MM-DD); it then stays as set
 * (a holiday added later does not move it). The store refuses (403) anyone but a steward, (409)
 * another status or a closed period (old or new due-by), and (400) a missing or malformed date.
 */
export function setClaimDueBy(sheetId: string, id: number, dueBy: string): Promise<Claim> {
  return postJson<Claim>(`${sheetBase(sheetId)}/claims/${id}/due-by`, { dueBy });
}

/** The kinds a proof can be. A proof added without a kind chosen is a receipt. */
export const PROOF_KINDS = ['receipt', 'photo'] as const;
export type ProofKind = (typeof PROOF_KINDS)[number];

/** How many of the claim's proofs are of the given kind. */
export function proofsOf(claim: Claim, kind: ProofKind): number {
  const photos = claim.photoProofs ?? 0;
  return kind === 'photo' ? photos : (claim.proofs ?? 0) - photos;
}

/**
 * The kinds the claim lacks a proof of to be settled or approved while it is above the proof
 * threshold: with the sheet's proof kinds (`kinds`, comma separated) set, each of those it has none
 * of; else none when it has any proof, all ('a proof') when it has none.
 */
export function missingProofKinds(claim: Claim, kinds: string): string[] {
  const listed = kinds.split(',').map((k) => k.trim()).filter((k): k is ProofKind => (PROOF_KINDS as readonly string[]).includes(k));
  if (listed.length === 0) return (claim.proofs ?? 0) === 0 ? ['proof'] : [];
  return listed.filter((k) => proofsOf(claim, k) === 0);
}

/**
 * Raise a claim's proofs count by one, a proof of the kind chosen (none chosen: a receipt). The
 * store refuses (409) a SETTLED or VOID claim and one dated in a closed period, and (400) an
 * unknown kind.
 */
export function addClaimProof(sheetId: string, id: number, kind?: ProofKind): Promise<Claim> {
  return postJson<Claim>(`${sheetBase(sheetId)}/claims/${id}/proof`, kind ? { kind } : {});
}

/**
 * Add a line (a label, a whole quantity of at least 1, a unit amount with two decimals) to a DRAFT
 * claim; its amount becomes the lines' total. The store refuses (400) a bad line, (409) a claim that
 * is not a draft or is due by a day in a closed period, and (423) one another user's editor locks.
 */
export function addClaimLine(sheetId: string, id: number, line: { label: string; qty: string; unit: string }): Promise<Claim> {
  return postJson<Claim>(`${sheetBase(sheetId)}/claims/${id}/lines`, line);
}

/** What a split did: the original as it is left, and the new claim split off it. */
export interface SplitResult {
  original: Claim;
  split: Claim;
}

/**
 * Split `amount` (more than 0.00, less than the claim's amount) off an OPEN claim into a new OPEN
 * claim. The store refuses (409) a claim that is not OPEN, is deferred or is dated in a closed
 * period, (403) a user whose role may not open a claim and (400) an amount out of range.
 */
export function splitClaim(sheetId: string, id: number, amount: string): Promise<SplitResult> {
  return postJson<SplitResult>(`${sheetBase(sheetId)}/claims/${id}/split`, { amount });
}

/**
 * Settle part of an OPEN claim: split `amount` off it as `splitClaim` does and settle the new claim at
 * once by the signed-in user (PENDING when the clerk limit says so); `split` is the new claim as
 * settled. The four-eyes and proof rules are judged on the original claim. Any refusal of the split
 * or the settle refuses the whole action (400, 403 or 409) and writes nothing.
 */
export function settleClaimPart(sheetId: string, id: number, amount: string): Promise<SplitResult> {
  return postJson<SplitResult>(`${sheetBase(sheetId)}/claims/${id}/settle-part`, { amount });
}

/**
 * Move a DRAFT, OPEN or PENDING claim to another person on the sheet (by the roles the permission matrix allows: steward unless set): it keeps its
 * number and date and loses any figure a statement bound it to. The store refuses (403) anyone but a
 * steward, (409) a settled or voided claim, one dated in a closed period or after the new person's
 * retirement, and (400) a move to the claim's own person.
 */
export function reassignClaim(sheetId: string, id: number, personId: number): Promise<Claim> {
  return putJson<Claim>(`${sheetBase(sheetId)}/claims/${id}/person`, { personId });
}

/** What a bulk open did: how many claims it opened and refused, and the claims it opened. */
export interface BulkOpenResult {
  opened: number;
  refused: number;
  claims: Claim[];
}

/**
 * Open the selected claims together: each that can be opened is, numbered in list order (people in
 * list order, newest claim first within a person); each that cannot is left as it is.
 */
export function bulkOpenClaims(sheetId: string, ids: number[]): Promise<BulkOpenResult> {
  return postJson<BulkOpenResult>(`${sheetBase(sheetId)}/claims-open`, { ids });
}

/** What a bulk settle did: how many claims it settled (or left PENDING) and refused, and the claims it changed. */
export interface BulkSettleResult {
  settled: number;
  refused: number;
  claims: Claim[];
  /** The number of the sheet's last bulk settle batch (this one, when it settled any); 0 for none. */
  lastBatch: number;
}

/**
 * Settle the selected claims together, each by the rules of settling one, in list order (people in
 * list order, newest claim first within a person); each that cannot be settled is left as it is.
 */
export function bulkSettleClaims(sheetId: string, ids: number[]): Promise<BulkSettleResult> {
  return postJson<BulkSettleResult>(`${sheetBase(sheetId)}/claims-settle`, { ids });
}

/** What a bulk move did: how many claims it moved and refused, and the claims it moved. */
export interface BulkReassignResult {
  reassigned: number;
  refused: number;
  claims: Claim[];
}

/**
 * Move the selected claims to one person together, each by the rules of moving one, in list order
 * (people in list order, newest claim first within a person); each that cannot be moved is left as it is.
 */
export function bulkReassignClaims(sheetId: string, ids: number[], personId: number): Promise<BulkReassignResult> {
  return postJson<BulkReassignResult>(`${sheetBase(sheetId)}/claims-reassign`, { ids, personId });
}

/** An amount with at most two decimals; a negative one is a correction. */
export function isAmount(text: string): boolean {
  return /^-?\d+(\.\d{1,2})?$/.test(text.trim());
}

/** Whether an amount is negative: the claim is a correction. */
export function isCorrection(amount: string): boolean {
  return toCents(amount) < 0;
}

/** A two-decimal amount in whole cents, so sums are exact. */
export function toCents(amount: string): number {
  const text = amount.trim();
  const negative = text.startsWith('-');
  const [whole, frac = ''] = text.replace(/^[-+]/, '').split('.');
  const cents = Number(whole) * 100 + Number((frac + '00').slice(0, 2));
  return negative ? -cents : cents;
}

/** Whole cents as a two-decimal amount. */
export function formatCents(cents: number): string {
  const abs = Math.abs(cents);
  return `${cents < 0 ? '-' : ''}${Math.floor(abs / 100)}.${String(abs % 100).padStart(2, '0')}`;
}

/** What a paste returns: how many lines went through, and their opened claims in the order of the lines. */
export interface PasteResult {
  added: number;
  claims: Claim[];
}

/**
 * Add and open a claim for every line of `text` (name,amount,date,note) for the named person, or
 * update and open the DRAFT the line matches (same person, date and note); every line is checked
 * first, and any refusal changes nothing.
 */
export function pasteClaims(sheetId: string, text: string): Promise<PasteResult> {
  return postJson<PasteResult>(`${sheetBase(sheetId)}/paste-claims`, { text });
}

/** What a bulk re-date did: how many claims it re-dated and refused, and the claims it re-dated. */
export interface BulkRedateResult {
  redated: number;
  refused: number;
  claims: Claim[];
}

/**
 * Re-date the selected claims together, each by the rules of re-dating one, in list order (people
 * in list order, newest claim first within a person); each that cannot be re-dated is left as it is.
 * A blank date is the sheet's today.
 */
export function bulkRedateClaims(sheetId: string, ids: number[], date: string): Promise<BulkRedateResult> {
  return postJson<BulkRedateResult>(`${sheetBase(sheetId)}/claims-redate`, { ids, date });
}

/** What a bulk void did: how many claims it voided and refused, and the claims it voided. */
export interface BulkVoidResult {
  voided: number;
  refused: number;
  claims: Claim[];
}

/**
 * Void the selected claims together, each exactly as the row's void does, in list order (people in
 * list order, newest claim first within a person), with the given void reason ('' for none); each
 * that cannot be voided is left as it is.
 */
export function bulkVoidClaims(sheetId: string, ids: number[], reason: string): Promise<BulkVoidResult> {
  return postJson<BulkVoidResult>(`${sheetBase(sheetId)}/claims-void`, { ids, reason });
}
