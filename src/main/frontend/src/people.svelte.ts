// The people on the active sheet, in the order they were added, each with their claims (newest first).
import { getJson, postJson } from './api/http';
import { session } from './session.svelte';
import { noteTags, notePersonTags, normalTags } from './tags.svelte';
import { loadPools } from './pools.svelte';
import { loadCrews } from './crews.svelte';
import { loadPeriods } from './periods.svelte';
import type { ProofKind } from './settings.svelte';
import { shares, fetchShares } from './shares.svelte';

/** A grade's code: A, B, C or one added to the sheet (one to three capital letters). */
export type Grade = string;
export type ClaimStatus = 'DRAFT' | 'OPEN' | 'PENDING' | 'SETTLED' | 'VOID' | 'DELETED' | 'REVIEW';
export type Claim = { id: number; personId: number;
  /** A steward waived its late charge: it bears none from then on. */
  waived: boolean;
  /** The user a steward assigned the claim's review to; null when none. */
  reviewAssignee?: string | null;
  /** Its place in the order claims are added: a forward-only rate applies only to claims added after it. */
  added: number; amount: string; date: string; note: string; status: ClaimStatus;
  /** Given when opened: the tree-wide number within the fiscal year of its due-by (FY2026-1, ...; older claims keep 1, 2, ...), or within its period (P1-1, X-1). */
  number: string | null;
  /** The due fixed when the claim was settled; null while it is live (not settled, or settled with no rate). */
  due: string | null;
  /** The signed-in user who opened the claim; null until it is opened. */
  openedBy: string | null;
  /** Bound by the person's last statement: it then shows and totals `statedDue` (null: n/a), the
   *  due as shown when bound (late charge and floor included), whether OPEN, PENDING or SETTLED. */
  stated: boolean;
  statedDue: string | null;
  /** The due-by, fixed when the claim was created: its date plus its person's own terms, else their grade's then, else the sheet's then. */
  dueBy: string;
  /** A correction (a negative amount): the number of the settled claim it corrects; null otherwise. */
  corrects: string | null;
  /** The claim's external reference (trimmed); null for none. Used at most once on a sheet, without regard to case. */
  ref: string | null;
  /** The claim's tags: trimmed, lower-cased, repeats dropped, sorted; empty for none. */
  tags: string[];
  /** The status log, oldest first: one line per status it has had, as
   *  `<STATUS> by <user> on <date> due=<due>` (the sheet's today and the due at that moment). */
  log: string[];
  /** The claim's comments, oldest first, as `<user> on <date>: <text>` (the sheet's today when written). */
  comments: string[];
  /** A DRAFT's lines, in the order added, as `<label> <qty> x <unit>`; with any, the claim's amount is
   *  their quantities times unit amounts added up. */
  lines: string[];
  /** The date an OPEN claim was deferred until; null when never deferred. See `deferred`. */
  deferredUntil: string | null;
  /** Held: an OPEN or PENDING held claim counts in no live due total (it stays in claimed), as a held person's claims do,
   *  unless a statement binds it. */
  held: boolean;
  /** How many proofs the claim has (0 unless raised). A claim due above the proof threshold in force
   *  on its date cannot be settled or approved while it has none. */
  proofs: number;
  /** How many of its proofs are receipts (a proof added with no kind chosen is a receipt). */
  proofReceipts: number;
  /** How many of its proofs are photos. */
  proofPhotos: number;
  /** A claim split off another: the number of the claim it was split from; null otherwise. */
  splitFrom: string | null;
  /** Added while its period was soft-closed. */
  lateEntry: boolean;
  /** The last sheet's today a reminder was written for the claim; null when never reminded. */
  reminded: string | null;
  /** The void reason chosen when the claim was voided; null for none. */
  voidReason: string | null;
  /** The settle batch the claim was settled (or sent to PENDING) in by a bulk settle; null when
   *  settled one at a time or not settled. */
  batch: number | null;
  /** The user whose open editor locks the claim for everyone else; null when no one is editing it. */
  lockedBy: string | null };
/** `resettle`: a steward fixes a SETTLED claim's due again at the figure it would have today. */
export type ClaimAction = 'open' | 'settle' | 'approve' | 'reject' | 'void' | 'resettle' | 'delete' | 'restore' | 'review';

/** Only OPEN, PENDING and SETTLED claims count toward claimed, due-total and every total, and an
 *  OPEN or PENDING claim of a person whose retirement date the sheet's today has reached counts
 *  toward none, unless a statement binds it. Holds take nothing out of the totals. */
export function counts(c: Claim, p: Person): boolean {
  return countsAs(c, c.status, p);
}

/** Whether the claim counts in a period ending on the day: by the status it had at the end of that
 *  day as its log records it (none: added after, so it does not count), left out when deferred or
 *  held as the live rules say. */
export function countsAtEnd(c: Claim, p: Person, end: string): boolean {
  const status = statusAt(c, end);
  return status !== null && countsAs(c, status, p);
}

const LOG_LINE = /^(\S+) by .* on (\d{4}-\d{2}-\d{2}) due=\S*$/;

/** The sheet's today when the claim last went to REVIEW, by its log; null when it never did. */
export function reviewDay(c: Claim): string | null {
  return lastDayIn(c, 'REVIEW');
}

/** The sheet's today when the claim last went to PENDING, by its log; null when it never did. */
export function pendingDay(c: Claim): string | null {
  return lastDayIn(c, 'PENDING');
}

function lastDayIn(c: Claim, status: ClaimStatus): string | null {
  let day: string | null = null;
  for (const line of c.log) {
    const m = LOG_LINE.exec(line);
    if (m && m[1] === status) day = m[2];
  }
  return day;
}

/** The claim's status at the end of the day by its log (the last line dated on or before it); null with none. */
export function statusAt(c: Claim, day: string): ClaimStatus | null {
  let status: ClaimStatus | null = null;
  for (const line of c.log) {
    const m = LOG_LINE.exec(line);
    if (m && m[2] <= day) status = m[1] as ClaimStatus;
  }
  return status;
}

// Retirement takes out only a claim still OPEN or PENDING now; one since settled or voided counts by
// its status then. A hold takes nothing out of the totals: it only keeps a held person out of pool cuts.
function countsAs(c: Claim, status: ClaimStatus, p: Person): boolean {
  if (deferred(c, session.today)) return false;
  return status === 'SETTLED'
    || ((status === 'OPEN' || status === 'PENDING')
      && (bound(c) || !live(c) || !retiredBy(p, session.today)));
}

/** Whether the claim counts toward claimed: as `counts`, except that a hold (the person's or the
 *  claim's) does not take it out; retirement still does. */
export function countsClaimed(c: Claim, p: Person): boolean {
  if (deferred(c, session.today)) return false;
  return c.status === 'SETTLED'
    || ((c.status === 'OPEN' || c.status === 'PENDING')
      && (bound(c) || !retiredBy(p, session.today)));
}

/** Whether the sheet's today has reached the person's retirement date: from then on their OPEN and
 *  PENDING claims leave every live total, as a hold covering every date would. */
export function retiredBy(p: Person, today: string | null): boolean {
  return p.retiredFrom !== null && today !== null && p.retiredFrom <= today;
}

/** A claim deferred until a date the sheet's today has not reached: it counts in no total, is
 *  not overdue, cannot be settled and no statement binds it. From that day on it is like any other.
 *  A deferral of a claim a statement binds takes effect only once the binding ends: while bound it
 *  counts and can be settled, and once unbound (still before the date) it leaves every total,
 *  settled or not. */
export function deferred(c: Claim, today: string | null): boolean {
  return c.deferredUntil !== null && !bound(c) && (today === null || today < c.deferredUntil);
}

/** Whether the date falls within the hold (both ends inclusive; no to-date: open-ended). */
export function covers(h: Hold, date: string): boolean {
  return h.from <= date && (h.to === null || date <= h.to);
}

/** OPEN or PENDING: not yet settled, so it goes overdue and a hold takes it out of the totals. */
export function live(c: Claim): boolean {
  return c.status === 'OPEN' || c.status === 'PENDING';
}

/** Whether the last statement binds the claim's figure: stated (OPEN, PENDING or SETTLED alike). */
export function bound(c: Claim): boolean {
  return c.stated;
}

/** The person's claims that count toward the totals. */
export function counted(p: Person): Claim[] {
  return p.claims.filter((c) => counts(c, p));
}
/** Whether the person is active: they have an OPEN or PENDING claim that counts, dated within the
 *  30 days up to and including the sheet's today. */
export function active(p: Person, today: string | null): boolean {
  if (today === null) return false;
  const d = new Date(today + 'T00:00:00Z');
  d.setUTCDate(d.getUTCDate() - 29);
  const since = d.toISOString().slice(0, 10);
  return p.claims.some((c) => live(c) && counts(c, p) && since <= c.date && c.date <= today);
}

/** A hold on a person, from its from-date to its to-date (null: open-ended), both inclusive. */
export type Hold = { from: string; to: string | null };
/** A grade recorded for a person, in force from its from-date. */
export type DatedGrade = { grade: Grade; from: string };
export type Person = { id: number; name: string;
  /** The first grade the person was given, in force from the beginning of time. */
  grade: Grade;
  /** The grades recorded since, each in force from its from-date, in from-date order. */
  grades: DatedGrade[];
  /** The version of the stored values, bumped by each save; an edit sends the version it loaded. */
  version: number; claims: Claim[];
  /** How many statements were taken, and the last one's due-total and date (null before the first). */
  statementCount: number; statedTotal: string | null; statementDate: string | null;
  /** The date the person is retired from; null while not retired. Set means retired at once, whatever the date. */
  retiredFrom: string | null;
  /** The sheet's today the retirement was recorded on; null (or absent) while not retired or not recorded. */
  retiredOn?: string | null;
  /** Whether the person has any hold. */
  held: boolean;
  /** The person's holds, in the order they were added. */
  holds: Hold[];
  /** The ids of the other people on the sheet named as this person's patrons. */
  patrons: number[];
  /** The users watching the person, in the order they started watching. */
  watchers: string[];
  /** The other names the person is found by (by the quick-add bar and the paste box), sorted as names are compared. */
  aliases: string[];
  /** One line per SNAPSHOT written for the person, oldest first: "<the day being left> <due-total>". */
  snapshotLines: string[];
  /** One line per statement still standing, oldest first by date: "<statement date> <due-total>". */
  statementLines: string[];
  /** The reason of the person's flag while it is in force on the sheet's today; null otherwise. */
  flag: string | null;
  /** The user who may approve or reject the person's PENDING claims as a steward may; null for none. */
  approver: string | null;
  /** Whether the name or an alias is used on another sheet of the sheet's tree (its ancestors and descendants). */
  clashing: boolean;
  /** The person's own terms in force on the sheet's today, in days, used in place of their grade's and the sheet's when a claim's
   *  due-by is fixed; null when they have none. */
  terms: number | null;
  /** The person's contact, trimmed and lower-cased, unique on the sheet; null when they have none. */
  contact: string | null;
  /** The sheet the person was transferred from; null when they were not transferred. */
  origin: string | null;
  /** The person's tags: trimmed, lower-cased, repeats dropped, sorted; empty for none. A claim
   *  counts for a tag in the tag totals when it or its person carries the tag. */
  tags: string[];
  /** The person's past retirements, in the order they were unretired. */
  retirements: Retirement[] };

/** A past retirement: from the date the person was retired from to the day they were unretired. */
export type Retirement = { from: string; to: string };

/** Whether the user watches the person. */
export function watchedBy(p: Person, user: string | null): boolean {
  return user !== null && p.watchers.includes(user);
}

/** A person with a retirement date set counts as retired, whatever the date. */
export function retired(p: Person): boolean {
  return p.retiredFrom !== null;
}

/** The person's timeline: one line per dated thing about them, in date order; on one date their
 *  grade changes, then claims (in the order added), then holds, then retirements, then unretirements. */
export function timeline(p: Person): string[] {
  const items: { date: string; rank: number; line: string }[] = [];
  for (const g of p.grades ?? []) items.push({ date: g.from, rank: 0, line: `${g.from} grade ${g.grade}` });
  for (const c of [...(p.claims ?? [])].reverse()) {
    items.push({ date: c.date, rank: 1, line: `${c.date} claim ${c.amount} ${c.status}` });
  }
  for (const h of p.holds ?? []) {
    items.push({ date: h.from, rank: 2, line: h.to ? `${h.from} hold to ${h.to}` : `${h.from} hold` });
  }
  for (const r of p.retirements ?? []) items.push({ date: r.from, rank: 3, line: `${r.from} retired` });
  if (p.retiredFrom) items.push({ date: p.retiredFrom, rank: 3, line: `${p.retiredFrom} retired` });
  for (const r of p.retirements ?? []) items.push({ date: r.to, rank: 4, line: `${r.to} unretired` });
  return items
    .map((item, i) => ({ ...item, i }))
    .sort((a, b) => (a.date < b.date ? -1 : a.date > b.date ? 1 : a.rank - b.rank || a.i - b.i))
    .map((item) => item.line);
}

/** The grades every sheet has; the sheet's own settings per grade cover these. */
export const BASE_GRADES: readonly Grade[] = ['A', 'B', 'C'];

/** The active sheet's grades, in the order they are listed: A, B and C, then those added to it.
 *  Kept up to date in place by grades.svelte.ts. */
export const GRADES: Grade[] = $state([...BASE_GRADES]);

/** The person's grade in force on the date: the recorded one with the latest from-date on or
 *  before it, else their first grade. */
export function gradeOn(p: Person, date: string | null): Grade {
  let best = p.grade;
  for (const g of p.grades) if (date !== null && g.from <= date) best = g.grade;
  return best;
}

/** How the screen shows a person's name: <name> (<grade in force on the sheet's today>). Exports,
 *  audit lines and selects keep the plain name. */
export function shownName(p: Person): string {
  return `${p.name} (${gradeOn(p, session.today)})`;
}

export const people = $state<{ list: Person[] }>({ list: [] });

/** The ids of the people quick-added from this screen since the people were last read from the
 *  store: a restricted user still sees the person they just added until the sheet is re-read. */
export const quickAdded = $state<{ ids: number[] }>({ ids: [] });

/** Whether the list shows retired people: belongs to the screen, off when it is first opened and
 *  left as it is by loading a sheet. */
export const view = $state<{ showRetired: boolean; sortBy: SortKey; hiddenColumns: Column[] }>({ showRetired: false, sortBy: 'added', hiddenColumns: [] });

/** The people list's columns this user's screen can switch off; a column switched off has no cell. */
export type Column = 'claimed' | 'due-total' | 'statement-count' | 'stated-total' | 'statement-date' | 'overdue-count'
  | 'overdue-total' | 'patrons' | 'backing' | 'hold' | 'retired' | 'terms' | 'contact' | 'aliases' | 'excess';
export const COLUMNS: Column[] = ['claimed', 'due-total', 'statement-count', 'stated-total', 'statement-date', 'overdue-count',
  'overdue-total', 'patrons', 'backing', 'hold', 'retired', 'terms', 'contact', 'aliases', 'excess'];

/** Whether the column shows on this screen. */
export function columnShown(c: Column): boolean {
  return !view.hiddenColumns.includes(c);
}

/** Switch a column on or off on this screen. */
export function setColumnShown(c: Column, on: boolean): void {
  const rest = view.hiddenColumns.filter((x) => x !== c);
  view.hiddenColumns = on ? rest : [...rest, c];
}

/** What the people list can be sorted on, on this user's screen only: added is list order. */
export type SortKey = 'added' | 'name' | 'grade' | 'due-total';
export const SORT_KEYS: SortKey[] = ['added', 'name', 'grade', 'due-total'];

/** A name as names are compared: trimmed and lower-cased. */
export function nameKey(name: string): string {
  return name.trim().toLowerCase();
}

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/people`;
}

function checked(name: string, grade: string, terms: string, contact: string, tags: string):
    { name: string; grade: string; terms: string; contact: string; tags: string } {
  const n = name.trim();
  if (!n) throw new Error('Enter a name.');
  if (!GRADES.includes(grade)) throw new Error('Choose one of the grades.');
  const t = terms.trim();
  if (t && !/^\d{1,5}$/.test(t)) throw new Error('Enter the terms as a whole number of days, 0 or more, or leave them blank.');
  return { name: n, grade, terms: t, contact: contact.trim().toLowerCase(), tags: normalTags(tags).join(',') };
}

/** The claims, and the people, ticked for a bulk action, by id. */
/** The sheet's last settle batch: the highest batch number on any of its claims; null with none. */
export function lastBatch(list: Person[]): number | null {
  let last: number | null = null;
  for (const p of list) for (const c of p.claims) if (c.batch != null && (last === null || c.batch > last)) last = c.batch;
  return last;
}

export const selection = $state<{ claims: number[]; people: number[] }>({ claims: [], people: [] });

export function togglePersonSelected(personId: number, on: boolean): void {
  const rest = selection.people.filter((id) => id !== personId);
  selection.people = on ? [...rest, personId] : rest;
}

export function toggleSelected(claimId: number, on: boolean): void {
  const rest = selection.claims.filter((id) => id !== claimId);
  selection.claims = on ? [...rest, claimId] : rest;
}

/** Re-read the sheet's people from the store; a ticked claim no longer on the sheet is unticked. */
export async function loadPeople(sheet: string): Promise<void> {
  const [list, shared] = await Promise.all([getJson<Person[]>(base(sheet)), fetchShares(sheet)]);
  people.list = list;
  shares.list = shared;
  quickAdded.ids = [];
  const ids = new Set(people.list.flatMap((p) => p.claims.map((c) => c.id)));
  selection.claims = selection.claims.filter((id) => ids.has(id));
  const personIds = new Set(people.list.map((p) => p.id));
  selection.people = selection.people.filter((id) => personIds.has(id));
}

/** Add a person; `terms` blank: they have no terms of their own; `contact` blank: no contact;
 *  `tags` comma separated (blank: none). */
export async function addPerson(sheet: string, name: string, grade: string, terms: string, contact: string, tags: string,
    termsFrom = ''): Promise<void> {
  const tFrom = termsFrom.trim();
  if (tFrom && !DATE.test(tFrom)) throw new Error("Enter the terms' from-date as YYYY-MM-DD.");
  const created = await postJson<Person>(base(sheet), { ...checked(name, grade, terms, contact, tags), termsFrom: tFrom });
  people.list.push(created);
  notePersonTags(created);
}

/** Save an edit of the person as loaded at `version`, recording the grade from `gradeFrom` (blank:
 *  the sheet's today; nothing when the grade is left as it is in force today); the server refuses
 *  it when someone else has saved the person since. */
export async function updatePerson(sheet: string, id: number, version: number, name: string, grade: string, gradeFrom: string, terms: string, contact: string, tags: string,
    termsFrom = ''): Promise<void> {
  const from = gradeFrom.trim();
  const tFrom = termsFrom.trim();
  const body = checked(name, grade, terms, contact, tags);
  if (from && !DATE.test(from)) throw new Error("Enter the grade's from-date as YYYY-MM-DD.");
  if (tFrom && !DATE.test(tFrom)) throw new Error("Enter the terms' from-date as YYYY-MM-DD.");
  const saved = await postJson<Person>(`${base(sheet)}/${id}`, { ...body, version, gradeFrom: from, termsFrom: tFrom });
  people.list = people.list.map((p) => (p.id === id ? saved : p));
  notePersonTags(saved);
}

/** Take the person's statement: binds their counting claims to their figures now, or as of the
 *  date `asOf` (on or before the sheet's today; blank: now). */
export async function takeStatement(sheet: string, id: number, asOf = ''): Promise<void> {
  const date = asOf.trim();
  if (date && !DATE.test(date)) throw new Error("Enter the statement's date as YYYY-MM-DD.");
  const saved = await postJson<Person>(`${base(sheet)}/${id}/statement`, date ? { asOf: date } : {});
  people.list = people.list.map((p) => (p.id === id ? saved : p));
}

/** Cancel the person's last statement (a steward's): its claims are live again. */
export async function cancelStatement(sheet: string, id: number): Promise<void> {
  const saved = await postJson<Person>(`${base(sheet)}/${id}/unstate`, {});
  people.list = people.list.map((p) => (p.id === id ? saved : p));
}

/** Retire the person from `date` (blank: the sheet's today). */
export async function retirePerson(sheet: string, id: number, date: string): Promise<void> {
  const d = date.trim();
  if (d && !/^\d{4}-\d{2}-\d{2}$/.test(d)) throw new Error('Enter the retirement date as YYYY-MM-DD.');
  const saved = await postJson<Person>(`${base(sheet)}/${id}/retire`, { date: d });
  people.list = people.list.map((p) => (p.id === id ? saved : p));
}

/** Unretire the person on the sheet's today: the server refuses anyone not retired. */
export async function unretirePerson(sheet: string, id: number): Promise<void> {
  const saved = await postJson<Person>(`${base(sheet)}/${id}/unretire`, {});
  people.list = people.list.map((p) => (p.id === id ? saved : p));
}

/** Swap the person with the one above (`up`) or below (`down`) in the list: the server refuses the
 *  top row moving up and the bottom row moving down, and answers the people in their new order. */
export async function movePerson(sheet: string, id: number, direction: 'up' | 'down'): Promise<void> {
  people.list = await postJson<Person[]>(`${base(sheet)}/${id}/move`, { direction });
}

/** Add a hold to the person from `from` (blank: the sheet's today) to `to` (blank: open-ended). */
export async function holdPerson(sheet: string, id: number, from: string, to: string): Promise<void> {
  const f = from.trim();
  const t = to.trim();
  if (f && !DATE.test(f)) throw new Error("Enter the hold's from-date as YYYY-MM-DD.");
  if (t && !DATE.test(t)) throw new Error("Enter the hold's to-date as YYYY-MM-DD.");
  if (f && t && t < f) throw new Error("The hold's to-date cannot be before its from-date.");
  const saved = await postJson<Person>(`${base(sheet)}/${id}/hold`, { from: f, to: t });
  people.list = people.list.map((p) => (p.id === id ? saved : p));
}

/** Flag the person (a steward's) with a reason until a date (blank: the sheet's today). */
export async function flagPerson(sheet: string, id: number, reason: string, until: string): Promise<void> {
  const r = reason.trim();
  const u = until.trim();
  if (r === '') throw new Error('Enter the reason for the flag.');
  if (u && !DATE.test(u)) throw new Error("Enter the flag's until-date as YYYY-MM-DD.");
  const saved = await postJson<Person>(`${base(sheet)}/${id}/flag`, { reason: r, until: u });
  people.list = people.list.map((p) => (p.id === id ? saved : p));
}

/** Name the user who may approve or reject the person's PENDING claims (blank: none). */
export async function setApprover(sheet: string, id: number, user: string): Promise<void> {
  const saved = await postJson<Person>(`${base(sheet)}/${id}/approver`, { user: user.trim() });
  people.list = people.list.map((p) => (p.id === id ? saved : p));
}

/** Start watching the person as the signed-in user, or stop when already watching. */
export async function toggleWatch(sheet: string, id: number): Promise<void> {
  const saved = await postJson<Person>(`${base(sheet)}/${id}/watch`, {});
  people.list = people.list.map((p) => (p.id === id ? saved : p));
}

/** Give the person an alias (trimmed); the server refuses one equal to any name or alias on the sheet. */
export async function addAlias(sheet: string, id: number, alias: string): Promise<void> {
  if (alias.trim() === '') throw new Error('Enter an alias.');
  const saved = await postJson<Person>(`${base(sheet)}/${id}/aliases`, { alias });
  people.list = people.list.map((p) => (p.id === id ? saved : p));
}

/** Transfer the person to another sheet by id: the server refuses anyone but a steward, a retired
 *  person, this sheet's own id and a name, alias or contact already on the other sheet. Re-reads the
 *  people, the pools, the crews and the periods, since the person leaves this sheet entirely. */
export async function transferPerson(sheet: string, id: number, toSheet: string): Promise<void> {
  if (toSheet.trim() === '') throw new Error('Enter the sheet to transfer to.');
  await postJson<unknown>(`${base(sheet)}/${id}/transfer`, { toSheet: toSheet.trim() });
  await Promise.all([loadPeople(sheet), loadPools(sheet), loadCrews(sheet), loadPeriods(sheet)]);
}

/** Undo the transfer that brought the person to this sheet, sending them back: the server refuses
 *  anyone but a steward, any day but the one they arrived and a person who did not arrive by
 *  transfer. Re-reads what a transfer re-reads. */
export async function undoTransfer(sheet: string, id: number): Promise<void> {
  await postJson<unknown>(`${base(sheet)}/${id}/transfer-undo`, {});
  await Promise.all([loadPeople(sheet), loadPools(sheet), loadCrews(sheet), loadPeriods(sheet)]);
}

/** Undo the last merge into the person, bringing the merged person back: the server refuses
 *  anyone but the steward who made it, any day but the sheet's today it was made, and a person with
 *  no merge to undo. Re-reads what a merge re-reads. */
export async function undoMerge(sheet: string, id: number): Promise<void> {
  await postJson<unknown>(`${base(sheet)}/${id}/merge-undo`, {});
  await Promise.all([loadPeople(sheet), loadPools(sheet), loadCrews(sheet), loadPeriods(sheet)]);
}

/** Merge the person into another on the sheet: the server refuses anyone but a steward, the
 *  person themselves and either of them retired. Re-reads the people, the pools, the crews and the periods,
 *  since the merge moves the person's claims, patrons, pool memberships and period totals. */
export async function mergePerson(sheet: string, id: number, intoId: number | null): Promise<void> {
  if (intoId === null) throw new Error('Choose the person to merge into.');
  await postJson<Person>(`${base(sheet)}/${id}/merge`, { intoId });
  await Promise.all([loadPeople(sheet), loadPools(sheet), loadCrews(sheet), loadPeriods(sheet)]);
}

/** Name another person on the sheet as the person's patron; the server refuses the person
 *  themselves and a patron named already. */
export async function addPatron(sheet: string, id: number, patronId: number | null): Promise<void> {
  if (patronId === null) throw new Error('Choose a patron.');
  if (patronId === id) throw new Error('A person cannot be their own patron.');
  const saved = await postJson<Person>(`${base(sheet)}/${id}/patrons`, { patronId });
  people.list = people.list.map((p) => (p.id === id ? saved : p));
}

/** The person's patrons, as people on the sheet. */
export function patronsOf(p: Person): Person[] {
  return p.patrons.map((id) => people.list.find((x) => x.id === id)).filter((x): x is Person => x !== undefined);
}

/** n / d rounded half to even (d more than 0). */
export function divHalfEven(n: number, d: number): number {
  const sign = n < 0 ? -1 : 1;
  const a = Math.abs(n);
  const q = Math.floor(a / d);
  const twice = (a % d) * 2;
  return sign * (twice > d || (twice === d && q % 2 === 1) ? q + 1 : q);
}

/** The person's patrons with their shares in hundredths (10000 is 100.00), in the order they were
 *  named: 100.00 split equally, each share rounded half to even to two decimals, with the remainder
 *  (100.00 less the shares added up) given to the first-named patron. */
export function patronShares(p: Person): { patron: Person; share: number }[] {
  const patrons = patronsOf(p);
  if (patrons.length === 0) return [];
  const each = divHalfEven(10000, patrons.length);
  const out = patrons.map((patron) => ({ patron, share: each }));
  out[0].share += 10000 - each * patrons.length;
  return out;
}

/** The person's backing in cents: the sum over the patrons of `figure(patron)` (in cents) times
 *  their share divided by 100, rounded half to even to the cent. */
export function backingCents(p: Person, figure: (patron: Person) => number): number {
  return divHalfEven(patronShares(p).reduce((sum, x) => sum + figure(x.patron) * x.share, 0), 10000);
}

const AMOUNT = /^-?(\d+(\.\d{1,2})?|\.\d{1,2})$/;
const NUMBER = /^(\d{1,9}|\S.{0,99}-\d{1,9})$/;
const DATE = /^\d{4}-\d{2}-\d{2}$/;

/** A claim's fields as sent. A negative amount is a correction and must name the number of the
 *  settled claim it corrects (the server checks that claim); any other claim names none. */
function checkedClaim(amount: string, date: string, note: string, corrects = '', ref = '', tags = ''):
    { amount: string; date: string; note: string; corrects: string; ref: string; tags: string } {
  const a = amount.trim();
  const d = date.trim();
  const k = corrects.trim();
  if (!a) throw new Error('Enter an amount.');
  if (!AMOUNT.test(a)) throw new Error('Enter an amount with up to two decimals.');
  if (d && !DATE.test(d)) throw new Error('Enter the date as YYYY-MM-DD.');
  if (k && !NUMBER.test(k)) throw new Error('Enter the number of the claim it corrects.');
  const negative = cents(a) < 0;
  if (negative && !k) throw new Error('A negative amount is a correction: enter the number of the settled claim it corrects.');
  if (!negative && k) throw new Error('Only a correction (a negative amount) corrects a claim.');
  return { amount: a, date: d, note: note.trim(), corrects: k, ref: ref.trim(), tags: normalTags(tags).join(',') };
}

/** An amount in whole cents, so sums are exact. */
export function cents(amount: string): number {
  const negative = amount.startsWith('-');
  const [whole, frac = ''] = (negative ? amount.slice(1) : amount).split('.');
  const value = Number(whole || '0') * 100 + Number((frac + '00').slice(0, 2));
  return negative ? -value : value;
}

/** Whole cents shown with two decimals. */
export function money(total: number): string {
  const abs = Math.abs(total);
  return `${total < 0 ? '-' : ''}${Math.floor(abs / 100)}.${String(abs % 100).padStart(2, '0')}`;
}

/** The sum of a person's counted (OPEN, PENDING and SETTLED) claims' amounts, in cents, leaving
 *  out corrections (claims that correct another). A hold (the person's or the claim's) does not take
 *  a claim out of claimed: only its due leaves the totals while held. */
export function claimedCents(p: Person): number {
  return p.claims.filter((c) => countsClaimed(c, p)).filter((c) => !c.corrects).reduce((sum, c) => sum + cents(c.amount), 0);
}

export async function addClaim(sheet: string, personId: number, amount: string, date: string, note: string, corrects: string, ref: string, tags = ''): Promise<void> {
  const created = await postJson<Claim>(`${base(sheet)}/${personId}/claims`, checkedClaim(amount, date, note, corrects, ref, tags));
  noteTags(created);
  const p = people.list.find((x) => x.id === personId);
  if (p) p.claims.unshift(created);
}

export async function updateClaim(sheet: string, claimId: number, amount: string, date: string, note: string, corrects: string, ref: string, tags = ''): Promise<void> {
  const saved = await postJson<Claim>(
    `/api/sheets/${encodeURIComponent(sheet)}/claims/${claimId}`,
    checkedClaim(amount, date, note, corrects, ref, tags),
  );
  noteTags(saved);
  const p = people.list.find((x) => x.id === saved.personId);
  if (p) p.claims = p.claims.map((c) => (c.id === claimId ? saved : c));
}

/** Open the claim's editor: the server locks the claim for everyone else, and refuses a claim that
 *  cannot be edited or that another user is editing. */
export async function lockClaim(sheet: string, claimId: number): Promise<Claim> {
  const saved = await postJson<Claim>(`/api/sheets/${encodeURIComponent(sheet)}/claims/${claimId}/edit`, {});
  const p = people.list.find((x) => x.id === saved.personId);
  if (p) p.claims = p.claims.map((c) => (c.id === claimId ? saved : c));
  return saved;
}

/** Close the claim's editor without saving, giving up its lock. */
export async function unlockClaim(sheet: string, claimId: number): Promise<void> {
  for (const p of people.list) for (const c of p.claims) if (c.id === claimId) c.lockedBy = null;
  const saved = await postJson<Claim>(`/api/sheets/${encodeURIComponent(sheet)}/claims/${claimId}/cancel`, {});
  const p = people.list.find((x) => x.id === saved.personId);
  if (p) p.claims = p.claims.map((c) => (c.id === claimId ? saved : c));
}

/** The sheet's today changed: every claim editor's lock is given up. */
export function releaseClaimLocks(): void {
  for (const p of people.list) for (const c of p.claims) c.lockedBy = null;
}

/** Open, settle, approve, reject (with a reason), void (with a reason from the sheet's list, while it has any) or re-settle a claim; the server refuses a change its
 *  status, or the user's role, does not allow. */
/** `on`: for a settle, the date it is made as of (blank: the sheet's today, as it is now). */
export async function changeClaimStatus(sheet: string, claimId: number, action: ClaimAction, reason = '', on = ''): Promise<void> {
  const r = reason.trim();
  const d = on.trim();
  if (action === 'reject' && !r) throw new Error('Enter a reason for the rejection.');
  const body = action === 'reject' || (action === 'void' && r) ? { reason: r } : action === 'settle' && d ? { on: d } : {};
  const saved = await postJson<Claim>(`/api/sheets/${encodeURIComponent(sheet)}/claims/${claimId}/${action}`, body);
  const p = people.list.find((x) => x.id === saved.personId);
  if (p) p.claims = p.claims.map((c) => (c.id === claimId ? saved : c));
}

/** Raise a claim's proofs count by one; the server refuses a SETTLED or VOID claim and a claim in a
 *  closed period. */
export async function addClaimProof(sheet: string, claimId: number, kind: ProofKind | '' = ''): Promise<void> {
  const saved = await postJson<Claim>(`/api/sheets/${encodeURIComponent(sheet)}/claims/${claimId}/proof`, kind ? { kind } : {});
  const p = people.list.find((x) => x.id === saved.personId);
  if (p) p.claims = p.claims.map((c) => (c.id === claimId ? saved : c));
}

/** Add a line to a DRAFT claim (a label, a whole quantity of at least 1, a unit amount with up to
 *  two decimals); the server refuses a claim that is not a DRAFT, in a closed period, or locked by
 *  another user, and sets the claim's amount to its lines added up. */
export async function addClaimLine(sheet: string, claimId: number, label: string, qty: string, unit: string): Promise<void> {
  const l = label.trim();
  const q = qty.trim();
  const u = unit.trim();
  if (!l) throw new Error('Enter a label for the line.');
  if (!/^\d{1,9}$/.test(q) || Number(q) < 1) throw new Error('Enter the quantity as a whole number of at least 1.');
  if (!/^(\d+(\.\d{1,2})?|\.\d{1,2})$/.test(u)) throw new Error('Enter the unit amount with up to two decimals.');
  const saved = await postJson<Claim>(`/api/sheets/${encodeURIComponent(sheet)}/claims/${claimId}/lines`, { label: l, qty: q, unit: u });
  const p = people.list.find((x) => x.id === saved.personId);
  if (p) p.claims = p.claims.map((c) => (c.id === claimId ? saved : c));
}

/** Comment on a claim; an empty comment is refused. */
export async function commentClaim(sheet: string, claimId: number, text: string): Promise<void> {
  const t = text.trim();
  if (!t) throw new Error('Enter a comment.');
  const saved = await postJson<Claim>(`/api/sheets/${encodeURIComponent(sheet)}/claims/${claimId}/comments`, { text: t });
  const p = people.list.find((x) => x.id === saved.personId);
  if (p) p.claims = p.claims.map((c) => (c.id === claimId ? saved : c));
}

/** Remind an OPEN or PENDING claim, once per sheet's today; the server refuses any other status and a
 *  second reminder on the same day. */
export async function remindClaim(sheet: string, claimId: number): Promise<void> {
  const saved = await postJson<Claim>(`/api/sheets/${encodeURIComponent(sheet)}/claims/${claimId}/remind`, {});
  const p = people.list.find((x) => x.id === saved.personId);
  if (p) p.claims = p.claims.map((c) => (c.id === claimId ? saved : c));
}

/** Assign a REVIEW claim to a user; the server refuses a blank user, anyone but a steward and any
 *  other status. */
export async function assignClaimReview(sheet: string, claimId: number, user: string): Promise<void> {
  const u = user.trim();
  if (!u) throw new Error('Enter the user to assign the review to.');
  const saved = await postJson<Claim>(`/api/sheets/${encodeURIComponent(sheet)}/claims/${claimId}/review-assign`, { user: u });
  const p = people.list.find((x) => x.id === saved.personId);
  if (p) p.claims = p.claims.map((c) => (c.id === claimId ? saved : c));
}

/** Waive an OPEN or PENDING claim's late charge; the server refuses anyone but a steward, any other
 *  status and a claim already waived. */
export async function waiveClaim(sheet: string, claimId: number): Promise<void> {
  const saved = await postJson<Claim>(`/api/sheets/${encodeURIComponent(sheet)}/claims/${claimId}/waive`, {});
  const p = people.list.find((x) => x.id === saved.personId);
  if (p) p.claims = p.claims.map((c) => (c.id === claimId ? saved : c));
}

/** Defer an OPEN claim until a date after the sheet's today; the server refuses a claim that is
 *  not OPEN, a date not after today and a claim in a closed period. */
export async function deferClaim(sheet: string, claimId: number, until: string): Promise<void> {
  const u = until.trim();
  if (!u) throw new Error('Enter the date to defer the claim until.');
  if (!DATE.test(u)) throw new Error('Enter the date to defer until as YYYY-MM-DD.');
  const saved = await postJson<Claim>(`/api/sheets/${encodeURIComponent(sheet)}/claims/${claimId}/defer`, { until: u });
  const p = people.list.find((x) => x.id === saved.personId);
  if (p) p.claims = p.claims.map((c) => (c.id === claimId ? saved : c));
}

/** Hold an OPEN or PENDING claim, or release it when held; the server refuses any other status. */
export async function holdClaim(sheet: string, claimId: number): Promise<void> {
  const saved = await postJson<Claim>(`/api/sheets/${encodeURIComponent(sheet)}/claims/${claimId}/hold`, {});
  const p = people.list.find((x) => x.id === saved.personId);
  if (p) p.claims = p.claims.map((c) => (c.id === claimId ? saved : c));
}

/** Give an OPEN or PENDING claim a new date (blank takes the sheet's today); the server refuses anyone
 *  but a steward, a date after the person's retirement, and a claim in, or a date inside, a closed
 *  period. Its due-by and any bound figure stay; its number may change with its period. */
export async function redateClaim(sheet: string, claimId: number, date: string): Promise<void> {
  const d = date.trim();
  if (d && !DATE.test(d)) throw new Error('Enter the new date as YYYY-MM-DD.');
  const saved = await postJson<Claim>(`/api/sheets/${encodeURIComponent(sheet)}/claims/${claimId}/redate`, { date: d });
  const p = people.list.find((x) => x.id === saved.personId);
  if (p) p.claims = p.claims.map((c) => (c.id === claimId ? saved : c));
}

/** Set the due-by of a DRAFT, OPEN or PENDING claim directly (blank takes the sheet's today); the
 *  server refuses anyone but a steward, any other status, and a due-by in a closed period. A due-by
 *  set this way stays as set: a holiday added later does not move it. */
export async function setClaimDueBy(sheet: string, claimId: number, dueBy: string): Promise<void> {
  const d = dueBy.trim();
  if (d && !DATE.test(d)) throw new Error('Enter the due-by as YYYY-MM-DD.');
  const saved = await postJson<Claim>(`/api/sheets/${encodeURIComponent(sheet)}/claims/${claimId}/due-by`, { dueBy: d });
  const p = people.list.find((x) => x.id === saved.personId);
  if (p) p.claims = p.claims.map((c) => (c.id === claimId ? saved : c));
}

/** Split an amount (more than 0.00, less than the claim's) off an OPEN claim: the claim keeps the
 *  rest and loses any figure a statement bound it to; the new OPEN claim is listed as its person's
 *  newest. The server refuses a claim not OPEN, deferred or in a closed period, and a user whose role
 *  may not open a claim. */
export async function splitClaim(sheet: string, claimId: number, amount: string): Promise<void> {
  const a = amount.trim();
  if (!a) throw new Error('Enter the amount to split off.');
  const saved = await postJson<{ original: Claim; split: Claim }>(
    `/api/sheets/${encodeURIComponent(sheet)}/claims/${claimId}/split`, { amount: a });
  const p = people.list.find((x) => x.id === saved.original.personId);
  if (p) p.claims = [saved.split, ...p.claims.map((c) => (c.id === claimId ? saved.original : c))];
}

/** Part-settle an OPEN claim: the amount is split off as splitClaim does and the new claim settled
 *  at once by the signed-in user (PENDING when the clerk limit says so). The server refuses the
 *  whole action when the split or the settle would be refused; the four-eyes and proof rules are
 *  judged on the original claim. */
export async function settlePartClaim(sheet: string, claimId: number, amount: string): Promise<void> {
  const a = amount.trim();
  if (!a) throw new Error('Enter the amount to settle.');
  const saved = await postJson<{ original: Claim; split: Claim }>(
    `/api/sheets/${encodeURIComponent(sheet)}/claims/${claimId}/settle-part`, { amount: a });
  const p = people.list.find((x) => x.id === saved.original.personId);
  if (p) p.claims = [saved.split, ...p.claims.map((c) => (c.id === claimId ? saved.original : c))];
}

/** Move a DRAFT, OPEN or PENDING claim to another person on the sheet (a steward's); it keeps its
 *  number and date, loses any figure a statement bound it to, and is listed as its new person's
 *  newest claim. The server refuses a settled or voided claim, and a user whose role the permission matrix does not allow to reassign. */
export async function reassignClaim(sheet: string, claimId: number, personId: number | null): Promise<void> {
  if (personId === null) throw new Error('Choose the person to move the claim to.');
  const saved = await postJson<Claim>(`/api/sheets/${encodeURIComponent(sheet)}/claims/${claimId}/reassign`, { personId });
  for (const p of people.list) {
    if (p.id !== saved.personId) p.claims = p.claims.filter((c) => c.id !== claimId);
  }
  const to = people.list.find((x) => x.id === saved.personId);
  if (to) to.claims = [saved, ...to.claims.filter((c) => c.id !== claimId)];
}

/** Open the ticked claims together: the server opens, in list order, each that can be opened and
 *  leaves the rest as they are. Re-reads the people and unticks every claim. */
export async function bulkOpen(sheet: string): Promise<{ opened: number; refused: number }> {
  if (selection.claims.length === 0) throw new Error('Tick the claims to open.');
  const result = await postJson<{ opened: number; refused: number }>(
    `/api/sheets/${encodeURIComponent(sheet)}/claims/open`, { claimIds: selection.claims });
  selection.claims = [];
  await loadPeople(sheet);
  return result;
}

/** Settle the ticked claims together: the server settles, in list order and by the rules of
 *  settling one claim, each that can be settled (one that goes to PENDING counts as settled) and
 *  leaves the rest as they are. Re-reads the people and unticks every claim. */
export async function bulkSettle(sheet: string): Promise<{ settled: number; refused: number }> {
  if (selection.claims.length === 0) throw new Error('Tick the claims to settle.');
  const result = await postJson<{ settled: number; refused: number }>(
    `/api/sheets/${encodeURIComponent(sheet)}/claims/settle`, { claimIds: selection.claims });
  selection.claims = [];
  await loadPeople(sheet);
  return result;
}

/** Void the ticked claims together, with `reason` (needed while the sheet has void reasons): the
 *  server voids, in list order and by the rules of voiding one claim, each that can be voided and
 *  leaves the rest as they are. Re-reads the people and unticks every claim. */
export async function bulkVoid(sheet: string, reason: string): Promise<{ voided: number; refused: number }> {
  if (selection.claims.length === 0) throw new Error('Tick the claims to void.');
  const result = await postJson<{ voided: number; refused: number }>(
    `/api/sheets/${encodeURIComponent(sheet)}/claims/void`, { claimIds: selection.claims, reason });
  selection.claims = [];
  await loadPeople(sheet);
  return result;
}

/** Move the ticked claims together to one person: the server moves, in list order and by the
 *  rules of moving one claim, each that can be moved and leaves the rest as they are. Re-reads the
 *  people and unticks every claim. */
export async function bulkReassign(sheet: string, personId: number | null): Promise<{ reassigned: number; refused: number }> {
  if (selection.claims.length === 0) throw new Error('Tick the claims to move.');
  if (personId === null) throw new Error('Choose the person to move the claims to.');
  const result = await postJson<{ reassigned: number; refused: number }>(
    `/api/sheets/${encodeURIComponent(sheet)}/claims/reassign`, { claimIds: selection.claims, personId });
  selection.claims = [];
  await loadPeople(sheet);
  return result;
}

/** Re-date the ticked claims together to `date` (blank: the sheet's today): the server re-dates, in
 *  list order and by the rules of re-dating one claim, each that can be re-dated and leaves the
 *  rest as they are. Re-reads the people and unticks every claim. */
export async function bulkRedate(sheet: string, date: string): Promise<{ redated: number; refused: number }> {
  if (selection.claims.length === 0) throw new Error('Tick the claims to re-date.');
  const d = date.trim();
  if (d && !/^\d{4}-\d{2}-\d{2}$/.test(d)) throw new Error('Enter the new date as YYYY-MM-DD.');
  const result = await postJson<{ redated: number; refused: number }>(
    `/api/sheets/${encodeURIComponent(sheet)}/claims/redate`, { claimIds: selection.claims, date: d });
  selection.claims = [];
  await loadPeople(sheet);
  return result;
}

/** Grade the ticked people together: the server gives each, in list order, the grade from the
 *  from-date (blank: the sheet's today) as the person form would. Re-reads the people and unticks
 *  every person. Answers how many were changed. */
export async function bulkGrade(sheet: string, grade: string, gradeFrom: string): Promise<number> {
  if (selection.people.length === 0) throw new Error('Tick the people to grade.');
  if (!GRADES.includes(grade)) throw new Error('Choose one of the grades.');
  const from = gradeFrom.trim();
  if (from && !/^\d{4}-\d{2}-\d{2}$/.test(from)) throw new Error("Enter the grade's from-date as YYYY-MM-DD.");
  const { graded } = await postJson<{ graded: number }>(`/api/sheets/${encodeURIComponent(sheet)}/people/grade`,
    { personIds: selection.people, grade, gradeFrom: from });
  selection.people = [];
  await loadPeople(sheet);
  return graded;
}

/** Retire the ticked people together from `date` (blank: the sheet's today): the server retires
 *  each, in list order, as the row's retire would. Re-reads the people and unticks every person.
 *  Answers how many were retired. */
export async function bulkRetire(sheet: string, date: string): Promise<number> {
  if (selection.people.length === 0) throw new Error('Tick the people to retire.');
  const d = date.trim();
  if (d && !/^\d{4}-\d{2}-\d{2}$/.test(d)) throw new Error('Enter the retirement date as YYYY-MM-DD.');
  const { retired } = await postJson<{ retired: number }>(`/api/sheets/${encodeURIComponent(sheet)}/people/retire`,
    { personIds: selection.people, date: d });
  selection.people = [];
  await loadPeople(sheet);
  return retired;
}

/** Hold the ticked people together from `from` (blank: the sheet's today) to `to` (blank:
 *  open-ended): the server holds each, in list order, as the row's hold would. Re-reads the people
 *  and unticks every person. Answers how many were held. */
export async function bulkHold(sheet: string, from: string, to: string): Promise<number> {
  if (selection.people.length === 0) throw new Error('Tick the people to hold.');
  const f = from.trim();
  const t = to.trim();
  if (f && !DATE.test(f)) throw new Error("Enter the hold's from-date as YYYY-MM-DD.");
  if (t && !DATE.test(t)) throw new Error("Enter the hold's to-date as YYYY-MM-DD.");
  if (f && t && t < f) throw new Error("The hold's to-date cannot be before its from-date.");
  const { held } = await postJson<{ held: number }>(`/api/sheets/${encodeURIComponent(sheet)}/people/hold`,
    { personIds: selection.people, from: f, to: t });
  selection.people = [];
  await loadPeople(sheet);
  return held;
}

/** Quick-add: a DRAFT claim of `amount`, dated the sheet's today, for the person named `name`
 *  (added first with grade A when not on the sheet). The server answers the person as they are now. */
export async function quickAdd(sheet: string, name: string, amount: string): Promise<void> {
  const n = name.trim();
  if (!n) throw new Error('Enter a name.');
  const { amount: a } = checkedClaim(amount, '', '');
  const saved = await postJson<Person>(`/api/sheets/${encodeURIComponent(sheet)}/quick-add`, { name: n, amount: a });
  if (people.list.some((p) => p.id === saved.id)) {
    people.list = people.list.map((p) => (p.id === saved.id ? saved : p));
  } else {
    people.list.push(saved);
  }
  if (!quickAdded.ids.includes(saved.id)) quickAdded.ids.push(saved.id);
}

/** Paste: lines of name,amount,date,note each add an OPEN claim for the named person (or update and
 *  open their matching DRAFT), all or none (the server checks every line first). Answers how many
 *  lines went through; the people are re-read. */
export async function pasteClaims(sheet: string, text: string): Promise<number> {
  if (!text.trim()) throw new Error('Paste at least one line of name,amount,date,note.');
  const { added } = await postJson<{ added: number }>(`/api/sheets/${encodeURIComponent(sheet)}/claims/paste`, { text });
  await loadPeople(sheet);
  return added;
}

/** Import people from lines of name,grade,terms,contact (the last two may be absent or blank): every
 *  line is checked first as the person form checks it, and one failing line refuses the whole import.
 *  A line naming a person on the sheet (by name or alias) updates them; the others add.
 *  Answers how many were added and how many updated. */
export async function importPeople(sheet: string, text: string): Promise<{ added: number; updated: number }> {
  if (!text.trim()) throw new Error('Paste at least one line of name,grade,terms,contact.');
  const { added, updated } = await postJson<{ added: number; updated: number }>(
    `/api/sheets/${encodeURIComponent(sheet)}/people/import`, { text });
  await loadPeople(sheet);
  return { added, updated: updated ?? 0 };
}
