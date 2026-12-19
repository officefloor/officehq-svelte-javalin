import { getJson, postJson } from './http';
import { deferred, isOpen, type Claim } from './claims';

/** A grade's code: one to three capital letters. A, B and C are on every sheet; others may be added. */
export type Grade = string;
/** The grades every sheet has; the active sheet's own are `gradeCodes()` in `state/grades.svelte`. */
export const GRADES: Grade[] = ['A', 'B', 'C'];
/** The form of a grade's code. */
export const GRADE_CODE = /^[A-Z]{1,3}$/;

/** A grade a person has from a date on, until their next later from-date. */
export interface GradeFrom {
  grade: Grade;
  /** YYYY-MM-DD, or null for the first grade, which applies from the beginning of time. */
  from: string | null;
}

/** The grade in force on a date: the one with the latest from-date on or before it, the first
 *  grade (no from-date) applying from the beginning of time; undefined when none does. */
export function gradeOn(grades: GradeFrom[], date: string): Grade | undefined {
  let best: GradeFrom | undefined;
  for (const g of grades) {
    if (g.from !== null && g.from > date) continue;
    if (best === undefined || (best.from ?? '') < (g.from ?? '')) best = g;
  }
  return best?.grade;
}

/** How the screen shows a person's name: `<name> (<grade in force on the date>)`. Exports, audit
 *  lines, the import and paste boxes and the selects of names keep the plain name. */
export function nameWithGrade(p: Person, date: string): string {
  return `${p.name} (${gradeOn(p.grades, date) ?? p.grade})`;
}

/** A hold of a person: from a date to an optional to-date (inclusive). While a hold is in
 *  force on the sheet's today the person gets no cut of the pools; their claims still count in every total. */
export interface Hold {
  /** YYYY-MM-DD. */
  from: string;
  /** YYYY-MM-DD, or null for a hold with no end. */
  to: string | null;
}

/** Whether a date (YYYY-MM-DD) falls within the hold. */
export function holdCovers(h: Hold, date: string): boolean {
  return date >= h.from && (h.to === null || date <= h.to);
}

export interface Person {
  id: number;
  name: string;
  /** The grade in force on the sheet's today when the person was read; show gradeOn(grades, today). */
  grade: Grade;
  /** Every grade the person has been given, by from-date (the first, with none, first). */
  grades: GradeFrom[];
  /** One more on every saved edit; an edit names the version it was loaded from. */
  version: number;
  /** Newest first. */
  claims: Claim[];
  /** How many statements have been taken for the person. */
  statementCount: number;
  /** The last statement's due-total, two decimals or n/a; null before the first statement. */
  statedTotal: string | null;
  /** The sheet's today when the last statement was taken (YYYY-MM-DD); null before the first. */
  statementDate: string | null;
  /** Every statement standing, oldest first: its date (YYYY-MM-DD) and due-total (two decimals or n/a). */
  statementLines: { date: string; dueTotal: string }[];
  /** The date the person is retired from (YYYY-MM-DD); null when not retired. Any date set counts
   *  as retired at once; from the day today reaches it, their open claims leave the live totals. */
  retiredFrom: string | null;
  /** The person's past retirements, in the order they ended: from the date retired from to the day unretired. */
  retirements: Retirement[];
  /** Whether the person has any hold. */
  held: boolean;
  /** The person's holds, by from-date. */
  holds: Hold[];
  /** The ids of the people on the sheet the person has named as their patrons. */
  patrons: number[];
  /** The users watching the person, in the order they started watching. */
  watchers: string[];
  /** The person's own terms in force on the sheet's today, in business days (those in force on a
   *  claim's date fix its due-by ahead of their grade's and the sheet's); null for none. */
  terms: number | null;
  /** The person's contact (trimmed and lower-cased); null for none. */
  contact: string | null;
  /** The person's aliases, sorted as names are compared (ignoring case). */
  aliases: string[];
  /** The sheet a transferred person came from; null for anyone not brought here by a transfer. */
  origin: string | null;
  /** Whether the person's name or an alias is already a name or alias on another sheet of the tree. */
  clashing: boolean;
  /** The person's tags, sorted and comma separated (each trimmed and lower-cased); null for none. */
  tags: string | null;
  /** One line per SNAPSHOT written for the person, oldest first: the day being left, then the due-total. */
  snapshots: string[];
  /** A steward's flag on the person: its reason, or null when never flagged. */
  flagReason: string | null;
  /** The last day (YYYY-MM-DD) the flag is in force, or null when never flagged. */
  flagUntil: string | null;
  /** The user name who may approve or reject the person's PENDING claims as a steward may; null for none. */
  approver: string | null;
}

/** The person's flag reason while it is in force on a day (on or before its until date); '' otherwise. */
export function flagShown(p: Person, today: string): string {
  return p.flagReason !== null && p.flagUntil !== null && today <= p.flagUntil ? p.flagReason : '';
}

/** A person's tags, sorted; empty when they have none. */
export function personTags(p: Person): string[] {
  return p.tags ? p.tags.split(',') : [];
}

/** A past retirement: from the date retired from to the sheet's today when unretired (YYYY-MM-DD). */
export interface Retirement {
  from: string;
  to: string;
}

/** Whether the sheet's today has reached the person's retirement date (today on or after it). */
export function retiredOn(p: Person, today: string): boolean {
  return p.retiredFrom !== null && p.retiredFrom <= today;
}

/** The person's claims that count in the live totals on the sheet's today: OPEN, PENDING and SETTLED
 *  ones, less the deferred ones and the OPEN and PENDING ones not bound by a statement once today reaches
 *  the person's retirement date. A hold (the person's or the claim's) takes no claim out of any total: it
 *  only takes the person's cut of the pools. */
export function liveClaims(p: Person, today: string): Claim[] {
  const retired = retiredOn(p, today);
  return p.claims.filter((c) => !deferred(c, today) && (c.status === 'SETTLED' || c.stated
    || !((c.status === 'OPEN' || c.status === 'PENDING') && retired)));
}

/** A person's claims that count toward claimed on the sheet's today: as liveClaims (a hold takes none out). */
export function claimedClaims(p: Person, today: string): Claim[] {
  return liveClaims(p, today);
}

/** How many days up to and including the sheet's today a claim's date may lie in for the person to be active. */
export const ACTIVE_DAYS = 30;

/** Whether a person is active on the sheet's today: they have an open (OPEN or PENDING) claim that
 *  counts (see liveClaims) dated within the ACTIVE_DAYS days up to and including today. */
export function isActive(p: Person, today: string): boolean {
  const start = new Date(`${today}T00:00:00Z`);
  start.setUTCDate(start.getUTCDate() - (ACTIVE_DAYS - 1));
  const from = start.toISOString().slice(0, 10);
  return liveClaims(p, today).some((c) => isOpen(c) && c.date >= from && c.date <= today);
}

export interface PersonInput {
  name: string;
  grade: Grade;
  /** The person's own terms in whole days; blank for none. */
  terms: string;
  /** The person's contact; blank for none. */
  contact: string;
  /** The person's tags, comma separated; blank for none. */
  tags: string;
}

/** An edit: the grade is recorded from `gradeFrom` (blank: the sheet's today), unless the grade is
 *  left as the row showed it with `gradeFrom` blank. */
export interface PersonEdit extends PersonInput {
  gradeFrom: string;
  /** The date the terms are recorded from, keeping those already recorded; blank: the terms are the
   *  person's from the beginning of time (unless left as the row showed them). */
  termsFrom: string;
}

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/people`;
}

/** Everyone on a sheet, in the order they were added. */
export function listPeople(sheet: string): Promise<Person[]> {
  return getJson<Person[]>(base(sheet));
}

export function addPerson(sheet: string, input: PersonInput): Promise<Person> {
  return postJson<Person>(base(sheet), input);
}

/** How an import went: how many people it added and how many it updated. */
export interface Imported {
  added: number;
  updated: number;
}

/** Add a person per line of name,grade,terms,contact, as the person form would, or update the person the
 * line names (by name or alias); refused whole if any line fails. */
export function importPeople(sheet: string, text: string): Promise<Imported> {
  return postJson<Imported>(`/api/sheets/${encodeURIComponent(sheet)}/import-people`, { text });
}

/** Take a statement for the person: records their due-total now and binds their counting claims to
 *  their figures; with a date (on or before the sheet's today), as the sheet stood at the end of that
 *  date. Answers the person as it now is. */
export function takeStatement(sheet: string, id: number, asOf = ''): Promise<Person> {
  return postJson<Person>(`${base(sheet)}/${id}/statement`, asOf === '' ? {} : { asOf });
}

/** Cancel the person's last statement (a steward only): the claims it bound are live again;
 *  answers the person as it now is. */
export function cancelStatement(sheet: string, id: number): Promise<Person> {
  return postJson<Person>(`${base(sheet)}/${id}/statement/cancel`, {});
}

/** Save an edit of the person as loaded at `version`. Rejects with an HttpError of status 412,
 *  whose body is the person as stored now, when someone else has saved the person since. */
export function updatePerson(sheet: string, id: number, version: number, input: PersonEdit): Promise<Person> {
  return postJson<Person>(`${base(sheet)}/${id}`, { ...input, version });
}

/** Unretire a retired person on the sheet's today; answers the person as it now is. Refused (422)
 *  for anyone not retired. */
export function unretirePerson(sheet: string, id: number): Promise<Person> {
  return postJson<Person>(`${base(sheet)}/${id}/unretire`, {});
}

/** Retire the person from a date (blank for the sheet's today); answers the person as it now is. */
export function retirePerson(sheet: string, id: number, from: string): Promise<Person> {
  return postJson<Person>(`${base(sheet)}/${id}/retire`, { from });
}

/** Add a hold to the person from a date (blank for the sheet's today) to an optional to-date (blank
 *  for none); answers the person as it now is. */
export function holdPerson(sheet: string, id: number, from: string, to: string): Promise<Person> {
  return postJson<Person>(`${base(sheet)}/${id}/hold`, { from, to });
}

/** Name another person on the sheet as the person's patron; answers the person as it now is.
 *  Refused (422) for the person themselves, (409) for someone already their patron. */
export function addPatron(sheet: string, id: number, patronId: number): Promise<Person> {
  return postJson<Person>(`${base(sheet)}/${id}/patrons`, { patronId });
}

/** Give the person an alias; answers the person as it now is. Refused (400) for a blank alias,
 *  (409) for one equal, as names are compared, to any name or alias on the sheet. */
export function addAlias(sheet: string, id: number, alias: string): Promise<Person> {
  return postJson<Person>(`${base(sheet)}/${id}/aliases`, { alias });
}

/** Merge the person into another; answers everyone on the sheet as they now are. Refused (403) for
 *  anyone but a steward, (400) for the person themselves, (422) when either of them is retired. */
export function mergePerson(sheet: string, id: number, intoId: number): Promise<Person[]> {
  return postJson<Person[]>(`${base(sheet)}/${id}/merge`, { intoId });
}

/** The steward who made the last merge into the person undoes it on the same sheet-today: the merged
 *  person is back at the end of the list with the claims and aliases that came from them. Answers
 *  everyone on the sheet. Refused (403) for anyone but that steward, (422) for a person with no merge
 *  to undo or on a later day, (409) when the merged person's name is in use again. */
export function undoMerge(sheet: string, id: number): Promise<Person[]> {
  return postJson<Person[]>(`${base(sheet)}/${id}/merge-undo`, {});
}

/** Swap the person with the one above (up) or below (down) them in the list; answers everyone on the
 *  sheet in the new order. Refused (422) for the top person moving up or the bottom one moving down. */
export function movePerson(sheet: string, id: number, direction: 'up' | 'down'): Promise<Person[]> {
  return postJson<Person[]>(`${base(sheet)}/${id}/move`, { direction });
}

/** A steward transfers the person to another sheet by id; answers everyone left on this sheet.
 *  Refused (403) for anyone but a steward, (400) for this sheet's own id, (422) for a retired person,
 *  (409) when the person's name, an alias or their contact is already on the other sheet. */
export function transferPerson(sheet: string, id: number, to: string): Promise<Person[]> {
  return postJson<Person[]>(`${base(sheet)}/${id}/transfer`, { to });
}

/** On the sheet a transfer brought the person to, a steward undoes it on the sheet-today they arrived:
 *  they go back to the sheet they came from by the transfer rules. Answers everyone left on this sheet.
 *  Refused (403) for anyone but a steward, (422) for a person not brought here by a transfer or on a
 *  later day, and as a transfer back would be refused. */
export function undoTransfer(sheet: string, id: number): Promise<Person[]> {
  return postJson<Person[]>(`${base(sheet)}/${id}/transfer-undo`, {});
}

/** A steward flags the person with a reason until a date (blank for the sheet's today); answers the
 *  person as it now is. Refused (403) for anyone but a steward, (400) for a blank reason. */
export function flagPerson(sheet: string, id: number, reason: string, until: string): Promise<Person> {
  return postJson<Person>(`${base(sheet)}/${id}/flag`, { reason, until });
}

/** Set the person's approver (blank: none). */
export function setPersonApprover(sheet: string, id: number, user: string): Promise<Person> {
  return postJson<Person>(`${base(sheet)}/${id}/approver`, { user });
}

/** Start (true) or stop (false) watching a person as the signed-in user. */
export function watchPerson(sheet: string, id: number, on: boolean): Promise<Person> {
  return postJson<Person>(`${base(sheet)}/${id}/watch`, { on });
}

export interface QuickAddInput {
  name: string;
  amount: string;
}

/** Quick-add a DRAFT claim of the amount, dated the sheet's today, for the person of that name,
 *  adding them first with grade A when the sheet has no one of that name. Answers the person as
 *  they now are, the new claim first; a refusal changes nothing. */
export function quickAdd(sheet: string, input: QuickAddInput): Promise<Person> {
  return postJson<Person>(`/api/sheets/${encodeURIComponent(sheet)}/quick-add`, input);
}

/** A steward (or a role the sheet's reassign permission allows) moves a DRAFT, OPEN or PENDING claim to another person on the sheet. Answers both
 *  people as they now are: the claim's old person, then its new one (the claim listed first). */
export function reassignClaim(sheet: string, claimId: number, personId: number): Promise<Person[]> {
  return postJson<Person[]>(`/api/sheets/${encodeURIComponent(sheet)}/claims/${claimId}/reassign`, { personId });
}

/** Give the selected people, in list order, the grade from a date (blank for the sheet's today),
 *  each exactly as an edit of the person would; answers how many were changed. */
export function bulkGrade(sheet: string, personIds: number[], grade: Grade, from: string): Promise<{ changed: number }> {
  return postJson<{ changed: number }>(`/api/sheets/${encodeURIComponent(sheet)}/bulk-grade`, { personIds, grade, from });
}

/** n / d rounded half to even, for whole n and positive whole d. */
function divHalfEven(n: number, d: number): number {
  const q = Math.floor(n / d);
  const r = n - q * d;
  return r * 2 > d || (r * 2 === d && q % 2 !== 0) ? q + 1 : q;
}

/** The shares of a person's patrons in hundredths, in the order they were named: 100.00 split
 *  equally, each rounded half to even to two decimals, the remainder to the first-named patron. */
export function patronShares(patrons: number[]): { id: number; share: number }[] {
  if (patrons.length === 0) return [];
  const each = divHalfEven(10000, patrons.length);
  const shares = patrons.map((id) => ({ id, share: each }));
  shares[0].share += 10000 - each * patrons.length;
  return shares;
}

/** cents × share / 100 in cents, rounded half to even (the share in hundredths). */
export function shareOf(cents: number, share: number): number {
  return cents < 0 ? -divHalfEven(-cents * share, 10000) : divHalfEven(cents * share, 10000);
}

/** Retire the selected people, in list order, from a date (blank for the sheet's today), each
 *  exactly as the row's retire would; answers how many were retired. */
export function bulkRetire(sheet: string, personIds: number[], from: string): Promise<{ retired: number }> {
  return postJson<{ retired: number }>(`/api/sheets/${encodeURIComponent(sheet)}/bulk-retire`, { personIds, from });
}

/** Hold the selected people together, in list order, as the row's hold does: how many were held. */
export function bulkHold(sheet: string, personIds: number[], from: string, to: string): Promise<{ held: number }> {
  return postJson<{ held: number }>(`/api/sheets/${encodeURIComponent(sheet)}/bulk-hold`, { personIds, from, to });
}

/** The person's timeline: one line per dated thing about them, by date, and on one date their
 *  grade changes, then their claims, then holds, then retirements, then unretirements; things of
 *  one kind on one date by their line's text. The first grade (no from-date) is not dated and has no line. */
export function timeline(p: Person): string[] {
  const kinds = ['grade', 'claim', 'hold', 'retired', 'unretired'] as const;
  const items: { date: string; kind: number; text: string }[] = [];
  const add = (date: string, kind: (typeof kinds)[number], text: string) =>
    items.push({ date, kind: kinds.indexOf(kind), text: `${date} ${text}` });
  for (const g of p.grades) if (g.from !== null) add(g.from, 'grade', `grade ${g.grade}`);
  for (const c of p.claims) add(c.date, 'claim', `claim ${c.amount} ${c.status}`);
  for (const h of p.holds) add(h.from, 'hold', h.to === null ? 'hold' : `hold to ${h.to}`);
  for (const r of p.retirements) {
    add(r.from, 'retired', 'retired');
    add(r.to, 'unretired', 'unretired');
  }
  if (p.retiredFrom !== null) add(p.retiredFrom, 'retired', 'retired');
  items.sort((a, b) => (a.date < b.date ? -1 : a.date > b.date ? 1 : a.kind - b.kind || (a.text < b.text ? -1 : a.text > b.text ? 1 : 0)));
  return items.map((it) => it.text);
}
