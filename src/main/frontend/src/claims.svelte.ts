// The claims on the active sheet, newest first. Amounts travel as text with two decimals.
import { getJson, postJson } from './api/http';
import { session, shownToday } from './session.svelte';

/** PENDING: settled by a clerk above the clerk limit, awaiting a steward; it counts as OPEN and, like any claim that counts, is bound by a statement.
 *  REVIEW: opened with a due above the review threshold, awaiting a steward's review; it has no number yet and counts nowhere.
 *  DELETED: a deleted draft; it counts nowhere and can be restored to DRAFT on the sheet's today it was deleted. */
export type ClaimStatus = 'DRAFT' | 'OPEN' | 'PENDING' | 'SETTLED' | 'VOID' | 'DELETED' | 'REVIEW';

export type Claim = { id: number; personId: number; amount: string; date: string; note: string; status: ClaimStatus;
  /** The sheet's number for the claim, given when it is opened and kept when it is voided; none for a draft. */
  number: string | null;
  /** The due fixed when the claim was settled (two decimals); null while its due is live. */
  due: string | null;
  /** The user who opened the claim; null for a claim never opened. */
  openedBy: string | null;
  /** Whether the person's last statement bound the claim to a figure. */
  stated: boolean;
  /** The figure the claim was bound to (two decimals); null when it had none. */
  statedDue: string | null;
  /** The number of the SETTLED claim a correction (a negative amount) corrects; null for an ordinary claim. */
  corrects: string | null;
  /** The day the claim is due by (YYYY-MM-DD), fixed when it was created. */
  dueBy: string;
  /** Every status the claim has had, oldest first. */
  log: ClaimLogEntry[];
  /** The date (YYYY-MM-DD) an OPEN claim was deferred until; null when never deferred. */
  deferredUntil: string | null;
  /** How many proofs the claim has. */
  proofs: number;
  /** How many of its proofs are photos (the rest are receipts); null (or absent) in a reply that does not report it. */
  photos?: number | null;
  /** The number of the claim this one was split off; null for a claim not split off another. */
  splitFrom?: string | null;
  /** The user whose open editor locks the claim for everyone else; null (or absent) while unlocked. */
  lockedBy?: string | null;
  /** Whether the claim was added while the period containing its due-by was soft-closed; null (or absent)
   *  in a reply that does not report it. */
  lateEntry?: boolean | null;
  /** The last sheet-today (YYYY-MM-DD) a reminder was written for the claim; null (or absent) when never
   *  reminded, or in a reply that does not report it. */
  remindedOn?: string | null;
  /** The claim's external reference ('' for none); null (or absent) in a reply that does not report it. */
  ref?: string | null;
  /** The claim's tags, sorted and comma separated ('' for none); null (or absent) in a reply that does not report them. */
  tags?: string | null;
  /** The number of the bulk settle (batch) that settled the claim; null for none, absent in a reply that does not report it. */
  batch?: number | null;
  /** Whether a steward waived the claim's late charge (it bears none from then on); null (or absent) in a reply
   *  that does not report it. */
  waived?: boolean | null;
  /** Whether the claim is held (a held claim still counts in every total); null (or
   *  absent) in a reply that does not report it. */
  held?: boolean | null };

/** A claim from a reply, keeping the late entry, reminded date, reference and tags `old` had when the reply does not report them
 *  (a reminded date is never cleared). */
function kept(old: Claim, c: Claim): Claim {
  return {
    ...c,
    lateEntry: c.lateEntry ?? old.lateEntry ?? false,
    remindedOn: c.remindedOn ?? old.remindedOn ?? null,
    ref: c.ref ?? old.ref ?? '',
    tags: c.tags ?? old.tags ?? '',
    batch: c.batch ?? old.batch ?? null,
    waived: c.waived ?? old.waived ?? false,
    photos: c.photos ?? old.photos ?? 0,
    held: c.held ?? old.held ?? false,
  };
}

/** A status a claim had: who set it, the sheet's today then (YYYY-MM-DD), and its due as computed then (two decimals, or n/a). */
export type ClaimLogEntry = { status: ClaimStatus; by: string; date: string; due: string };

/** A status change a claim can be asked for. */
export type ClaimAction = 'open' | 'settle' | 'approve' | 'reject' | 'void' | 'delete' | 'restore' | 'review';

/** Whether a claim counts as open: OPEN, or PENDING. */
export function isOpen(c: Claim): boolean {
  return c.status === 'OPEN' || c.status === 'PENDING';
}

/** Whether a claim is deferred on `today`: deferred until a date `today` has not reached, and not bound by a
 *  statement. A deferred claim counts in no total, is not overdue and cannot be settled; from that date on it is
 *  OPEN like any other. While a statement binds it the deferral waits, taking effect once the binding ends. */
export function isDeferred(c: Claim, today: string | null = shownToday()): boolean {
  return !c.stated && c.deferredUntil !== null && today !== null && today < c.deferredUntil;
}

/** A hold on a person, from a date to a date (both YYYY-MM-DD and inclusive); `to` null is open-ended. */
export type Hold = { from: string; to: string | null };

/** Whether `date` falls within one of `holds`. */
export function inHold(holds: Hold[], date: string): boolean {
  return holds.some((h) => h.from <= date && (h.to === null || date <= h.to));
}

/** A hold over every date: what a person's retirement is from the day the sheet's today reaches it. */
const ALWAYS: Hold = { from: '0000-01-01', to: null };

/** What applies to a person's live totals in place of their holds: a hold takes nothing out of a total (it only
 *  keeps them from a pool's cut), but from the day the sheet's `today` reaches their `retiredFrom` date, a hold
 *  over every date (their open claims leave every live total, unless bound). */
export function liveHolds(p: { retiredFrom: string | null }, today: string | null = shownToday()): Hold[] {
  return claimedHolds(p, today);
}

/** A person's retirement as it applies to claimed: from the day the sheet's `today` reaches their `retiredFrom`
 *  date, a hold over every date; their own holds do not take a claim out of claimed. */
export function claimedHolds(p: { retiredFrom: string | null }, today: string | null = shownToday()): Hold[] {
  return p.retiredFrom !== null && today !== null && p.retiredFrom <= today ? [ALWAYS] : [];
}

/** Whether a claim counts toward claimed: as {@link counts}, but a hold (the person's or the claim's) does not
 *  take it out; `holds` is the person's retirement ({@link claimedHolds}). */
export function countsClaimed(c: Claim, holds: Hold[] = []): boolean {
  if (isDeferred(c)) return false;
  if (c.status === 'SETTLED') return true;
  if (!isOpen(c)) return false;
  return c.stated || !inHold(holds, c.date);
}

/** Whether a claim counts toward the due figures: only open (OPEN, PENDING) and SETTLED claims do, and
 *  an open claim dated within one of its person's `holds` counts in no live total, unless a statement binds it. */
export function counts(c: Claim, holds: Hold[] = []): boolean {
  if (isDeferred(c)) return false;
  if (c.status === 'SETTLED') return true;
  if (!isOpen(c)) return false;
  const bound = c.stated;
  return bound || !inHold(holds, c.date);
}

/** `used` is every tag the store says was ever used on the sheet, as last read. */
/** `lastBatch` is the number of the sheet's last settle batch; null when there has been none. */
export const claims = $state<{ sheet: string | null; list: Claim[]; used: string[]; comments: ClaimComment[]; lines: ClaimLine[]; shares: ClaimShare[]; assignees: ReviewAssignee[]; lastBatch: number | null }>({ sheet: null, list: [], used: [], comments: [], lines: [], shares: [], assignees: [], lastBatch: null });

/** A comment written on a claim: by whom, on the sheet's today then (YYYY-MM-DD), and its text. */
export type ClaimComment = { id: number; claimId: number; by: string; date: string; text: string };

/** A claim's comments, in the order they were written. */
export function commentsOf(claimId: number): ClaimComment[] {
  return claims.comments.filter((m) => m.claimId === claimId);
}

/** Ask the store to add a comment to a claim; an empty one (or any refused change) rejects. */
export async function addComment(claimId: number, text: string): Promise<void> {
  const sheet = session.sheet;
  const m = await postJson<ClaimComment>(`/api/claims/${claimId}/comments`, { sheet, user: session.user, text });
  if (claims.sheet === sheet && !claims.comments.some((x) => x.id === m.id)) claims.comments = [...claims.comments, m];
}

/** A line of a DRAFT claim: its label, a whole quantity (at least 1) and a unit amount (two decimals). */
export type ClaimLine = { id: number; claimId: number; label: string; qty: number; unit: string };

/** A claim's lines, in the order they were added. */
export function linesOf(claimId: number): ClaimLine[] {
  return claims.lines.filter((l) => l.claimId === claimId);
}

/** Ask the store to add a line to a DRAFT claim; its amount becomes its lines' total. A refused line rejects. */
export async function addLine(claimId: number, f: { label: string; qty: string; unit: string }): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ line: ClaimLine; amount: string }>(`/api/claims/${claimId}/lines`, { sheet, user: session.user, ...f });
  if (claims.sheet !== sheet) return;
  if (!claims.lines.some((x) => x.id === r.line.id)) claims.lines = [...claims.lines, r.line];
  const c = claims.list.find((x) => x.id === claimId);
  if (c) c.amount = r.amount;
}

/** A share of a claim held by another person on the sheet: their percent of its due (two decimals). */
export type ClaimShare = { id: number; claimId: number; personId: number; share: string };

/** A claim's shares, in the order they were added. */
export function sharesOf(claimId: number): ClaimShare[] {
  return claims.shares.filter((s) => s.claimId === claimId);
}

/** A holder's part of a claim's due, in cents: the due times the share divided by 100, rounded half to even. */
export function partCents(dueCents: number, share: string): number {
  const num = dueCents * cents(share); // the part is num / 10 000 cents
  const negative = num < 0;
  const a = Math.abs(num);
  let q = Math.floor(a / 10_000);
  const r = a - q * 10_000;
  if (r > 5_000 || (r === 5_000 && q % 2 !== 0)) q += 1;
  return negative ? -q : q;
}

/** Ask the store to share a claim with another person; a refused share rejects. */
export async function shareClaim(claimId: number, personId: number, share: string): Promise<void> {
  const sheet = session.sheet;
  const s = await postJson<ClaimShare>(`/api/claims/${claimId}/shares`, { sheet, user: session.user, personId, share });
  if (claims.sheet === sheet && !claims.shares.some((x) => x.id === s.id)) claims.shares = [...claims.shares, s];
}

/** The user a steward assigned a REVIEW claim to (kept once the claim is reviewed). */
export type ReviewAssignee = { claimId: number; user: string };

/** The user a claim's review is assigned to; '' for none. */
export function assigneeOf(claimId: number): string {
  return claims.assignees.find((a) => a.claimId === claimId)?.user ?? '';
}

/** How many REVIEW claims are assigned to `user`. */
export function reviewsAssignedTo(user: string | null): number {
  if (!user) return 0;
  return claims.list.filter((c) => c.status === 'REVIEW' && assigneeOf(c.id) === user).length;
}

/** Ask the store to assign a REVIEW claim's review to a user; a refused assignment rejects. */
export async function assignReview(claimId: number, assignee: string): Promise<void> {
  const sheet = session.sheet;
  const a = await postJson<ReviewAssignee>(`/api/claims/${claimId}/review-assign`, { sheet, user: session.user, assignee });
  if (claims.sheet === sheet) claims.assignees = [...claims.assignees.filter((x) => x.claimId !== a.claimId), a];
}

/** A claim's tags as a list ([] for none). */
export function tagsOf(c: Claim): string[] {
  return c.tags ? c.tags.split(',') : [];
}

/** A claim's tags as the claim shows them: sorted, comma and space separated. */
export function shownTags(c: Claim): string {
  return tagsOf(c).join(', ');
}

/** Every tag ever used on the sheet, sorted: those the store has kept and those the claims carry now. */
export function sheetTags(): string[] {
  return [...new Set([...claims.used, ...claims.list.flatMap(tagsOf)])].sort();
}

/** An amount the form accepts: 0.00 or more, up to two decimals. */
export const AMOUNT = /^\d+(\.\d{1,2})?$/;

/** An amount the claim form accepts: AMOUNT, or a negative one for a correction. */
export const SIGNED_AMOUNT = /^-?\d+(\.\d{1,2})?$/;

/** A claim number, as a correction names the claim it corrects: a sheet-wide number, or one within
 *  a period (<period name>-<n>, X-<n> for a claim in no period). */
export const NUMBER = /^(\d+|.+-\d+)$/;

/** An amount (two decimals) in whole cents, so sums are exact. */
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

/** The claims of one person, newest first. */
export function claimsOf(personId: number): Claim[] {
  return claims.list.filter((c) => c.personId === personId);
}

/** The sum of a person's claims that count toward claimed ({@link countsClaimed}), in cents, given the person's
 *  retirement as `holds` ({@link claimedHolds}); a hold leaves a claim in claimed. A correction (a claim that
 *  corrects another) is left out of claimed. */
export function claimedOf(personId: number, holds: Hold[] = []): number {
  return claimsOf(personId).reduce((sum, c) => sum + (countsClaimed(c, holds) && !c.corrects ? cents(c.amount) : 0), 0);
}

/** Re-read the claims of `sheet` from the store; a reply for a sheet no longer active is dropped. */
export async function loadClaims(sheet: string): Promise<void> {
  if (claims.sheet !== sheet) {
    claims.sheet = sheet;
    claims.list = [];
    claims.used = [];
    claims.comments = [];
    claims.lines = [];
    claims.shares = [];
    claims.assignees = [];
    claims.lastBatch = null;
    selection.ids = [];
  }
  const [list, used, comments, lines, shares, assignees, batch] = await Promise.all([
    getJson<Claim[]>(`/api/sheets/${encodeURIComponent(sheet)}/claims`),
    getJson<string[]>(`/api/sheets/${encodeURIComponent(sheet)}/tags`),
    getJson<ClaimComment[]>(`/api/sheets/${encodeURIComponent(sheet)}/comments`),
    getJson<ClaimLine[]>(`/api/sheets/${encodeURIComponent(sheet)}/claim-lines`),
    getJson<ClaimShare[]>(`/api/sheets/${encodeURIComponent(sheet)}/claim-shares`),
    getJson<ReviewAssignee[]>(`/api/sheets/${encodeURIComponent(sheet)}/review-assignees`),
    getJson<{ last: number | null }>(`/api/sheets/${encodeURIComponent(sheet)}/settle-batch`),
  ]);
  if (session.sheet === sheet) {
    claims.sheet = sheet;
    claims.list = list;
    claims.used = used;
    claims.comments = comments;
    claims.lines = lines;
    claims.shares = shares;
    claims.assignees = assignees;
    claims.lastBatch = batch.last;
  }
}

/** `ref` is the external reference (blank for none; the store trims it and refuses one already used on the sheet).
 *  `tags` is comma separated (blank for none; the store trims and lower-cases each, drops repeats and sorts them). */
export type ClaimInput = { amount: string; date: string; note: string; corrects: string; ref: string; tags: string };

export async function addClaim(personId: number, f: ClaimInput): Promise<void> {
  const sheet = session.sheet;
  const c = await postJson<Claim>(`/api/people/${personId}/claims`, { sheet, user: session.user, ...f });
  if (claims.sheet === sheet) claims.list.unshift(c);
}

/** Paste lines of name,amount,date,note (a note ending in ` #<reference>` gives the claim that reference): the store adds a claim
 *  per line (or updates the DRAFT the line matches) and opens it, in order, or refuses (rejects) the whole paste when any line
 *  fails the claim form's or the open's rules. The sheet's claims are re-read. Returns how many lines went through. */
export async function pasteClaims(text: string): Promise<number> {
  const sheet = session.sheet;
  const r = await postJson<{ added: number; claims: Claim[] }>('/api/claims/paste', { sheet, user: session.user, text });
  if (claims.sheet === sheet) await loadClaims(sheet);
  return r.added;
}

export async function updateClaim(id: number, f: ClaimInput): Promise<void> {
  const sheet = session.sheet;
  const c = await postJson<Claim>(`/api/claims/${id}`, { sheet, user: session.user, ...f });
  if (claims.sheet === sheet) {
    const i = claims.list.findIndex((x) => x.id === id);
    if (i >= 0) claims.list[i] = kept(claims.list[i], c);
  }
}

/** Lock a claim for its editor: refused (rejects) when it cannot be edited or another user's editor holds it. */
export async function lockClaim(id: number): Promise<void> {
  const sheet = session.sheet;
  await postJson(`/api/claims/${id}/lock`, { sheet, user: session.user });
  const locked = claims.sheet === sheet ? claims.list.find((x) => x.id === id) : undefined;
  if (!locked) return;
  // The store released any other claim of the same person this user had locked: their one editor moved.
  for (const c of claims.list) if (c.personId === locked.personId && c.lockedBy === session.user) c.lockedBy = null;
  locked.lockedBy = session.user;
}

/** Release the user's own lock on a claim: its editor was cancelled. */
export async function unlockClaim(id: number): Promise<void> {
  const sheet = session.sheet;
  const c = claims.list.find((x) => x.id === id);
  if (c && c.lockedBy === session.user) c.lockedBy = null;
  await postJson(`/api/claims/${id}/unlock`, { sheet, user: session.user });
}

/** Ask the store to move a claim's status on; a change it does not allow is refused (rejects). A settle with `on`
 *  (a date, blank for none) freezes the claim's due as it stood at the end of that day. */
export async function changeStatus(id: number, action: ClaimAction, reason = '', on = ''): Promise<void> {
  const sheet = session.sheet;
  const c = await postJson<Claim>(`/api/claims/${id}/${action}`, { sheet, user: session.user, reason, on });
  if (claims.sheet === sheet) {
    const i = claims.list.findIndex((x) => x.id === id);
    if (i >= 0) claims.list[i] = kept(claims.list[i], c);
  }
}

/** How many of a claim's proofs are of `kind`. */
export function proofsOfKind(c: Claim, kind: 'receipt' | 'photo'): number {
  const photos = c.photos ?? 0;
  return kind === 'photo' ? photos : (c.proofs ?? 0) - photos;
}

/** Ask the store to add a proof of `kind` to a claim (blank: none chosen, a receipt; not a SETTLED or VOID one, nor one in a
 *  closed period); a refused one rejects. */
export async function addProof(id: number, kind = ''): Promise<void> {
  const sheet = session.sheet;
  const c = await postJson<Claim>(`/api/claims/${id}/proof`, { sheet, user: session.user, kind });
  if (claims.sheet === sheet) {
    const i = claims.list.findIndex((x) => x.id === id);
    if (i >= 0) claims.list[i] = kept(claims.list[i], c);
  }
}

/** Ask the store to defer an OPEN claim until a date after the sheet's today; a refused deferral rejects. */
export async function deferClaim(id: number, until: string): Promise<void> {
  const sheet = session.sheet;
  const c = await postJson<Claim>(`/api/claims/${id}/defer`, { sheet, user: session.user, until });
  if (claims.sheet === sheet) {
    const i = claims.list.findIndex((x) => x.id === id);
    if (i >= 0) claims.list[i] = kept(claims.list[i], c);
  }
}

/** Ask the store to hold an OPEN or PENDING claim, or release it when held; a refused one rejects. */
export async function holdClaim(id: number): Promise<void> {
  const sheet = session.sheet;
  const c = await postJson<Claim>(`/api/claims/${id}/hold`, { sheet, user: session.user });
  if (claims.sheet === sheet) {
    const i = claims.list.findIndex((x) => x.id === id);
    if (i >= 0) claims.list[i] = kept(claims.list[i], c);
  }
}

/** Ask the store to remind an OPEN or PENDING claim, once per sheet-today; a refused reminder rejects. */
export async function remindClaim(id: number): Promise<void> {
  const sheet = session.sheet;
  const c = await postJson<Claim>(`/api/claims/${id}/remind`, { sheet, user: session.user });
  if (claims.sheet === sheet) {
    const i = claims.list.findIndex((x) => x.id === id);
    if (i >= 0) claims.list[i] = kept(claims.list[i], c);
  }
}

/** Ask the store to waive an OPEN or PENDING claim's late charge (a steward only, once); a refused waiver rejects. */
export async function waiveClaim(id: number): Promise<void> {
  const sheet = session.sheet;
  const c = await postJson<Claim>(`/api/claims/${id}/waive`, { sheet, user: session.user });
  if (claims.sheet === sheet) {
    const i = claims.list.findIndex((x) => x.id === id);
    if (i >= 0) claims.list[i] = kept(claims.list[i], c);
  }
}

/** Ask the store to re-settle a SETTLED claim (a steward only, outside closed periods): its due is frozen again
 *  at today's figure as an open claim bound by no statement. A refused re-settle rejects. */
export async function resettleClaim(id: number): Promise<void> {
  const sheet = session.sheet;
  const c = await postJson<Claim>(`/api/claims/${id}/resettle`, { sheet, user: session.user });
  if (claims.sheet === sheet) {
    const i = claims.list.findIndex((x) => x.id === id);
    if (i >= 0) claims.list[i] = kept(claims.list[i], c);
  }
}

/** Ask the store to re-date an OPEN or PENDING claim (a steward only; its due-by outside closed periods, not after its person's
 *  retirement). Its due-by, so its period and number, and any figure a statement bound it to stay.
 *  A refused re-dating rejects. */
export async function redateClaim(id: number, date: string): Promise<void> {
  const sheet = session.sheet;
  const c = await postJson<Claim>(`/api/claims/${id}/redate`, { sheet, user: session.user, date });
  if (claims.sheet === sheet) {
    const i = claims.list.findIndex((x) => x.id === id);
    if (i >= 0) claims.list[i] = kept(claims.list[i], c);
  }
}

/** Ask the store to set a DRAFT, OPEN or PENDING claim's due-by directly (a steward only; neither from nor into a
 *  closed period). A due-by set this way stays as set; its overdue, late charge and period follow it.
 *  A refused setting rejects. */
export async function setClaimDueBy(id: number, date: string): Promise<void> {
  const sheet = session.sheet;
  const c = await postJson<Claim>(`/api/claims/${id}/due-by`, { sheet, user: session.user, date });
  if (claims.sheet === sheet) {
    const i = claims.list.findIndex((x) => x.id === id);
    if (i >= 0) claims.list[i] = kept(claims.list[i], c);
  }
}

/** Ask the store to split an amount (more than 0.00, less than the claim's) off an OPEN claim: the claim keeps
 *  the rest, unbound by any statement, and a new OPEN claim with the amount is listed as its person's newest. A refused split rejects. */
export async function splitClaim(id: number, amount: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ claim: Claim; split: Claim }>(`/api/claims/${id}/split`, { sheet, user: session.user, amount });
  if (claims.sheet === sheet) {
    const i = claims.list.findIndex((x) => x.id === id);
    if (i >= 0) claims.list[i] = kept(claims.list[i], r.claim);
    claims.list.unshift(r.split);
  }
}

/** Ask the store to part-settle an OPEN claim: the amount is split off as by a split, and the claim split off is settled
 *  at once by the signed-in user (PENDING when the clerk limit says so). All or nothing: a refused one rejects. */
export async function settlePartClaim(id: number, amount: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ claim: Claim; split: Claim }>(`/api/claims/${id}/settle-part`, { sheet, user: session.user, amount });
  if (claims.sheet === sheet) {
    const i = claims.list.findIndex((x) => x.id === id);
    if (i >= 0) claims.list[i] = kept(claims.list[i], r.claim);
    claims.list.unshift(r.split);
  }
}

/** Ask the store to move a claim to another person (a steward only; DRAFT, OPEN or PENDING); it comes back
 *  unbound by any statement and is listed as its new person's newest claim. A refused move rejects. */
export async function reassignClaim(id: number, personId: number): Promise<void> {
  const sheet = session.sheet;
  const c = await postJson<Claim>(`/api/claims/${id}/reassign`, { sheet, user: session.user, personId });
  if (claims.sheet === sheet) {
    const old = claims.list.find((x) => x.id === id);
    claims.list = [old ? kept(old, c) : c, ...claims.list.filter((x) => x.id !== id)];
  }
}

/** The claims selected (by their checkbox) for a bulk action, by id. */
export const selection = $state<{ ids: number[] }>({ ids: [] });

export function isSelected(id: number): boolean {
  return selection.ids.includes(id);
}

export function setSelected(id: number, on: boolean): void {
  if (on && !isSelected(id)) selection.ids.push(id);
  if (!on) selection.ids = selection.ids.filter((x) => x !== id);
}

/** Move the selected claims on together through a bulk endpoint: the store moves each that can be,
 *  in list order, and leaves each that cannot as it is. The claims it moved replace the shown ones;
 *  the selection is cleared. */
async function bulkChange(path: string): Promise<{ done: number; refused: number }> {
  const sheet = session.sheet;
  const ids = [...selection.ids];
  const r = await postJson<{ refused: number; claims: Claim[]; batch?: number | null }>(path, { sheet, user: session.user, ids });
  if (claims.sheet === sheet) {
    if (r.batch != null) claims.lastBatch = r.batch;
    for (const c of r.claims) {
      const i = claims.list.findIndex((x) => x.id === c.id);
      if (i >= 0) claims.list[i] = kept(claims.list[i], c);
    }
  }
  selection.ids = selection.ids.filter((x) => !ids.includes(x));
  return { done: r.claims.length, refused: r.refused };
}

/** Open the selected claims together; each takes the sheet's next number. */
export async function bulkOpen(): Promise<{ opened: number; refused: number }> {
  const r = await bulkChange('/api/claims/bulk-open');
  return { opened: r.done, refused: r.refused };
}

/** Settle the selected claims together, each by the rules of settling one claim; one that goes to
 *  PENDING counts as settled. */
export async function bulkSettle(): Promise<{ settled: number; refused: number }> {
  const r = await bulkChange('/api/claims/bulk-settle');
  return { settled: r.done, refused: r.refused };
}

/** Move the selected claims to another person together, each by the rules of moving one claim, in list
 *  order; each moved claim is listed as its new person's newest, and each that cannot be moved is left as
 *  it is. The selection is cleared. */
export async function bulkReassign(personId: number): Promise<{ reassigned: number; refused: number }> {
  const sheet = session.sheet;
  const ids = [...selection.ids];
  const r = await postJson<{ reassigned: number; refused: number; claims: Claim[] }>('/api/claims/bulk-reassign',
    { sheet, user: session.user, ids, personId });
  if (claims.sheet === sheet) {
    for (const c of r.claims) {
      const old = claims.list.find((x) => x.id === c.id);
      claims.list = [old ? kept(old, c) : c, ...claims.list.filter((x) => x.id !== c.id)];
    }
  }
  selection.ids = selection.ids.filter((x) => !ids.includes(x));
  return { reassigned: r.reassigned, refused: r.refused };
}

/** Re-date the selected claims together, each by the rules of re-dating one claim, in list order; each
 *  that cannot be re-dated is left as it is. The selection is cleared. */
export async function bulkRedate(date: string): Promise<{ redated: number; refused: number }> {
  const sheet = session.sheet;
  const ids = [...selection.ids];
  const r = await postJson<{ redated: number; refused: number; claims: Claim[] }>('/api/claims/bulk-redate',
    { sheet, user: session.user, ids, date });
  if (claims.sheet === sheet) {
    for (const c of r.claims) {
      const i = claims.list.findIndex((x) => x.id === c.id);
      if (i >= 0) claims.list[i] = kept(claims.list[i], c);
    }
  }
  selection.ids = selection.ids.filter((x) => !ids.includes(x));
  return { redated: r.redated, refused: r.refused };
}

/** Void the selected claims together, each exactly as the row's void does (with `reason`, blank for none), in
 *  list order; each that cannot be voided is left as it is. The selection is cleared. */
export async function bulkVoid(reason: string): Promise<{ voided: number; refused: number }> {
  const sheet = session.sheet;
  const ids = [...selection.ids];
  const r = await postJson<{ voided: number; refused: number; claims: Claim[] }>('/api/claims/bulk-void',
    { sheet, user: session.user, ids, reason });
  if (claims.sheet === sheet) {
    for (const c of r.claims) {
      const i = claims.list.findIndex((x) => x.id === c.id);
      if (i >= 0) claims.list[i] = kept(claims.list[i], c);
    }
  }
  selection.ids = selection.ids.filter((x) => !ids.includes(x));
  return { voided: r.voided, refused: r.refused };
}
