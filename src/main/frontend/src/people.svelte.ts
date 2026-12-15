// The people on the active sheet, in their list positions (a new person goes to the end). Re-read from the store whenever
// a sheet is loaded.
import { HttpError, getJson, postJson, putJson } from './api/http';
import { addLoadedClaim, claimsOf, keepSheetTags, refreshClaims, replacePersonClaims, type Claim } from './claims.svelte';

/** A grade's code: A, B, C, or one of one to three capital letters added to the sheet (see grades.svelte.ts). */
export type Grade = string;
/** A hold from a date to an optional to-date (null: no end), both inclusive (yyyy-mm-dd). */
export type Hold = { from: string; to: string | null };
/** A past retirement: from the date retired from to the sheet's today they were unretired on (yyyy-mm-dd). */
export type Retirement = { from: string; to: string };
/** A snapshot line: the day the sheet's today left (yyyy-mm-dd) and the person's due-total as it stood on it. */
export type SnapshotLine = { day: string; dueTotal: string };
/** A statement line: the sheet's today it was taken (yyyy-mm-dd) and its due-total. */
export type StatementLine = { date: string; dueTotal: string };
/** A grade a person has from a date (yyyy-mm-dd); `from` null applies from the beginning of time. */
export type GradeFrom = { grade: Grade; from: string | null };
/** `version` rises by one on every save; an edit names the version it loaded. */
/** `grade` is the grade in force on the sheet's today when the person was read; `grades` every
 *  grade they have, each from a date (the first one undated). */
export type Person = { id: number; name: string; grade: Grade; grades: GradeFrom[]; version: number;
  /** How many statements the person has had; the last one's due-total and date (null with none). */
  statementCount: number; statedTotal: string | null; statementDate: string | null;
  /** The date the person is retired from (null when not retired). Set at all, they count as retired. */
  retiredFrom: string | null;
  /** Their past retirements, oldest first: a claim dated after a from and before its to is refused. */
  retirements: Retirement[];
  /** One per SNAPSHOT written for them, oldest first. */
  snapshots: SnapshotLine[];
  /** Their standing statements, oldest first by date (those a merge brought over among them). */
  statements: StatementLine[];
  /** The reason of the person's flag while it is in force (the sheet's today on or before its
   *  until-date): only a steward may open their claims. null when not flagged or past its date. */
  flag: string | null;
  /** The user who may approve or reject the person's PENDING claims as a steward may; null for none. */
  approver: string | null;
  /** Whether the person has any hold. */
  held: boolean;
  /** Their holds, in the order they were added: only their OPEN claims dated within one (and not
   *  bound by a statement) are left out of the live totals. */
  holds: Hold[];
  /** The ids of the other people on the sheet the person has named as their patrons. */
  patronIds: number[];
  /** The person's own terms in days in force on the sheet's today (null for none): their terms are
   *  dated, and a claim's due-by is fixed from those in force on its date, when any, rather than
   *  from their grade's or the sheet's terms. */
  terms: number | null;
  /** The person's contact, trimmed and lower-cased (null for none); unique on the sheet. */
  contact: string | null;
  /** The person's tags: trimmed, lower-cased, repeats dropped, sorted (empty when none). A claim
   *  counts in a tag's due-total when it or its person carries the tag. */
  tags: string[];
  /** The person's aliases, sorted as names are compared (without regard to case). */
  aliases: string[];
  /** Whether the name or an alias is already used on another sheet of the sheet's tree (its
   *  ancestors and descendants): every save of them through the person form is then refused until
   *  it renames them to a name that does not clash. */
  clashing: boolean;
  /** The sheet the person was transferred from (null when never transferred). */
  origin: string | null };

/** An edit refused because someone else saved the person since it was loaded; `current` is the
 *  person as the store holds it now. */
export class StaleEdit extends Error {
  constructor(readonly current: Person) {
    super('person was saved by someone else');
  }
}

/** The grade in force on a date (yyyy-mm-dd): the one with the latest from-date on or before it. */
export function gradeOn(grades: GradeFrom[], date: string): Grade | null {
  let found: GradeFrom | null = null;
  for (const g of grades) {
    if (g.from !== null && g.from > date) continue;
    if (found === null || (g.from !== null && (found.from === null || g.from > found.from))) found = g;
  }
  return found?.grade ?? null;
}

/** `addedHere`: the people this screen added since the sheet was loaded. They stay listed for a
 *  restricted user, who may not otherwise see them, until the sheet is loaded again. */
export const people = $state<{ sheet: string | null; list: Person[]; addedHere: number[] }>({ sheet: null, list: [], addedHere: [] });

/** Whether retired people are listed. Belongs to the screen: off when it is first opened, and left
 *  as it is when a sheet is loaded. */
export const peopleView = $state<{ showRetired: boolean; sortBy: PeopleSort }>({ showRetired: false, sortBy: 'added' });

/** What the people list is shown sorted by. Belongs to the screen only: list order (positions,
 *  rollups, actions in list order) is untouched by it. 'added' is list order. */
export type PeopleSort = 'added' | 'name' | 'grade' | 'due-total';
export const PEOPLE_SORTS: PeopleSort[] = ['added', 'name', 'grade', 'due-total'];

/** A name in the form names are compared in (trimmed, without regard to case). */
export const nameKey = (name: string): string => name.trim().toLowerCase();

export const isRetired = (p: Person): boolean => p.retiredFrom !== null;

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/people`;
}

/** The ids of the people the signed-in user watches on the active sheet. */
export const watches = $state<{ ids: number[] }>({ ids: [] });

export const isWatched = (p: Person): boolean => watches.ids.includes(p.id);

/** The people ticked for a bulk action, by id. Cleared when a sheet is loaded. */
export const personSelection = $state<{ ids: number[] }>({ ids: [] });

export function togglePersonSelected(id: number, on: boolean): void {
  const rest = personSelection.ids.filter((x) => x !== id);
  personSelection.ids = on ? [...rest, id] : rest;
}

export async function loadPeople(sheet: string): Promise<void> {
  people.sheet = sheet;
  people.list = [];
  people.addedHere = [];
  personSelection.ids = [];
  watches.ids = [];
  const [list, watched] = await Promise.all([getJson<Person[]>(base(sheet)),
    getJson<number[]>(`/api/sheets/${encodeURIComponent(sheet)}/watches`)]);
  if (people.sheet === sheet) {
    people.list = list;
    watches.ids = watched;
  }
}

/** Start (true) or stop (false) the signed-in user watching the person. */
export async function setWatched(sheet: string, id: number, watched: boolean): Promise<void> {
  const r = await postJson<{ personId: number; watched: boolean }>(`${base(sheet)}/${id}/watch`, { watched });
  if (people.sheet !== sheet) return;
  const rest = watches.ids.filter((x) => x !== r.personId);
  watches.ids = r.watched ? [...rest, r.personId] : rest;
}

/** `terms` is the person's own terms in days, blank for none; `contact` blank for none; `tags`
 *  comma separated text. */
export async function addPerson(sheet: string, name: string, grade: Grade, terms: string, contact: string,
  tags: string, termsFrom = ''): Promise<void> {
  const p = await postJson<Person>(base(sheet), { name, grade, terms, termsFrom, contact, tags });
  if (people.sheet === sheet) keepSheetTags(p.tags);
  if (people.sheet === sheet && !people.list.some((x) => x.id === p.id)) people.list.push(p);
  if (people.sheet === sheet) people.addedHere.push(p.id);
}

function replace(sheet: string, p: Person): void {
  if (people.sheet !== sheet) return;
  const i = people.list.findIndex((x) => x.id === p.id);
  if (i >= 0) people.list[i] = p;
}

/** Puts people the server changed in place of their rows on the active sheet. */
export function replacePeople(sheet: string, list: Person[]): void {
  for (const p of list) replace(sheet, p);
}

/** Take the person's statement: binds their counting claims to their figures as of now, or as of
 *  `asOf` (a date on or before the sheet's today; blank: now). */
export async function takeStatement(sheet: string, id: number, asOf = ''): Promise<void> {
  const r = await postJson<{ person: Person; claims: Claim[] }>(`${base(sheet)}/${id}/statement`, asOf ? { asOf } : {});
  replacePersonClaims(sheet, id, r.claims);
  replace(sheet, r.person);
}

/** Cancel the person's last statement (a steward only): the claims it bound become live again. */
export async function cancelStatement(sheet: string, id: number): Promise<void> {
  const r = await postJson<{ person: Person; claims: Claim[] }>(`${base(sheet)}/${id}/statement/cancel`, {});
  replacePersonClaims(sheet, id, r.claims);
  replace(sheet, r.person);
}

/** Unretire a retired person on the sheet's today, keeping the retirement as a past one. */
export async function unretirePerson(sheet: string, id: number): Promise<void> {
  replace(sheet, await postJson<Person>(`${base(sheet)}/${id}/unretire`, {}));
}

/** Retire the person from `date` (blank: the sheet's today). Their claims keep counting. */
export async function retirePerson(sheet: string, id: number, date: string): Promise<void> {
  replace(sheet, await postJson<Person>(`${base(sheet)}/${id}/retire`, { date }));
}

/** Swap the person with the one above (up) or below (down) in the list; the store refuses moving
 *  the top person up or the bottom one down. Resolves once the list shows the store's new order. */
export async function movePerson(sheet: string, id: number, direction: 'up' | 'down'): Promise<void> {
  const list = await postJson<Person[]>(`${base(sheet)}/${id}/move`, { direction });
  if (people.sheet === sheet) people.list = list;
}

/** Whether a date (yyyy-mm-dd) falls within one of the person's holds. */
export function heldOn(p: Person, date: string): boolean {
  return p.holds.some((h) => h.from <= date && (h.to === null || date <= h.to));
}

/** Add a hold to the person from `from` (blank: the sheet's today) to `to` (blank: no end). */
export async function addHold(sheet: string, id: number, from: string, to: string): Promise<void> {
  replace(sheet, await postJson<Person>(`${base(sheet)}/${id}/hold`, { from, to }));
}

/** Sets the person's approver (a user name; blank clears it). */
export async function setApprover(sheet: string, id: number, user: string): Promise<void> {
  replace(sheet, await postJson<Person>(`${base(sheet)}/${id}/approver`, { user }));
}

/** A steward flags the person with a reason until a date (blank: the sheet's today). */
export async function flagPerson(sheet: string, id: number, reason: string, until: string): Promise<void> {
  replace(sheet, await postJson<Person>(`${base(sheet)}/${id}/flag`, { reason, until }));
}

/** Name another person on the sheet as the person's patron. */
export async function addPatron(sheet: string, id: number, patronId: number): Promise<void> {
  replace(sheet, await postJson<Person>(`${base(sheet)}/${id}/patrons`, { patronId }));
}

/** Give the person an alias: refused for a blank one, or one equal, as names are compared, to any
 *  name or alias on the sheet. */
export async function addAlias(sheet: string, id: number, alias: string): Promise<void> {
  replace(sheet, await postJson<Person>(`${base(sheet)}/${id}/aliases`, { alias }));
}

/** Merge the person into another (a steward only): their claims, aliases, patrons and pool
 *  memberships move to the other, and they leave the list. Re-reads the people and claims the
 *  server changed (the caller re-reads the pools). */
export async function mergePerson(sheet: string, id: number, intoId: number): Promise<void> {
  await postJson<Person>(`${base(sheet)}/${id}/merge`, { intoId });
  const [list] = await Promise.all([getJson<Person[]>(base(sheet)), refreshClaims(sheet)]);
  if (people.sheet !== sheet) return;
  people.list = list;
  personSelection.ids = personSelection.ids.filter((x) => list.some((p) => p.id === x));
  watches.ids = watches.ids.filter((x) => list.some((p) => p.id === x));
}

/** Undo the last merge into the person (only the steward who made it, on the same sheet-today): the
 *  merged person is back with the claims and aliases that came from them. Re-reads the people and
 *  claims the server changed (the caller re-reads the pools). */
export async function undoMerge(sheet: string, id: number): Promise<void> {
  await postJson<Person>(`${base(sheet)}/${id}/merge-undo`, {});
  const [list] = await Promise.all([getJson<Person[]>(base(sheet)), refreshClaims(sheet)]);
  if (people.sheet !== sheet) return;
  people.list = list;
}

/** Undo the transfer that brought the person to this sheet (a steward only, on the sheet-today they
 *  arrived): they go back to the sheet they came from. Re-reads the people and claims the server
 *  changed (the caller re-reads the pools). */
export async function undoTransfer(sheet: string, id: number): Promise<void> {
  await postJson<unknown>(`${base(sheet)}/${id}/transfer-undo`, {});
  const [list] = await Promise.all([getJson<Person[]>(base(sheet)), refreshClaims(sheet)]);
  if (people.sheet !== sheet) return;
  people.list = list;
  personSelection.ids = personSelection.ids.filter((x) => list.some((p) => p.id === x));
  watches.ids = watches.ids.filter((x) => list.some((p) => p.id === x));
}

/** Transfer the person to another sheet by its id (a steward only): they leave this sheet with
 *  their claims. Re-reads the people and claims the server changed (the caller re-reads the pools). */
export async function transferPerson(sheet: string, id: number, to: string): Promise<void> {
  await postJson<unknown>(`${base(sheet)}/${id}/transfer`, { to });
  const [list] = await Promise.all([getJson<Person[]>(base(sheet)), refreshClaims(sheet)]);
  if (people.sheet !== sheet) return;
  people.list = list;
  personSelection.ids = personSelection.ids.filter((x) => list.some((p) => p.id === x));
  watches.ids = watches.ids.filter((x) => list.some((p) => p.id === x));
}

/** Save an edit of the person at the version the editor loaded; rejects with StaleEdit (after
 *  showing the current person) when someone else has saved it since. */
/** `gradeFrom` is the date the grade applies from (blank: the sheet's today); a save leaving the
 *  grade as the row showed it, with a blank from-date, records no grade. `termsFrom` is the date
 *  the terms apply from (blank: the beginning of time); a save leaving the terms as the row showed
 *  them, with a blank from-date, records no terms. */
export async function updatePerson(sheet: string, id: number, name: string, grade: Grade, gradeFrom: string,
  terms: string, contact: string, tags: string, version: number, termsFrom = ''): Promise<void> {
  try {
    const p = await putJson<Person>(`${base(sheet)}/${id}`, { name, grade, gradeFrom, terms, termsFrom, contact, tags, version });
    if (people.sheet === sheet) keepSheetTags(p.tags);
    replace(sheet, p);
  } catch (e) {
    const body = e instanceof HttpError && e.status === 409 ? (e.body as { error?: string; current?: Person } | null) : null;
    if (body?.error === 'stale' && body.current) {
      replace(sheet, body.current);
      throw new StaleEdit(body.current);
    }
    throw e;
  }
}

/** Quick-add: a DRAFT claim of `amount`, dated the sheet's today with an empty note, for the person
 *  named `name` (matched trimmed and without regard to case); a name not on the sheet adds that
 *  person first, with grade A. One change: a refusal stores nothing. */
export async function quickAdd(sheet: string, name: string, amount: string): Promise<void> {
  const r = await postJson<{ person: Person; claim: Claim; personAdded: boolean }>(
    `/api/sheets/${encodeURIComponent(sheet)}/quick-add`, { name, amount });
  if (people.sheet === sheet && !people.list.some((x) => x.id === r.person.id)) people.list.push(r.person);
  if (people.sheet === sheet && r.personAdded) people.addedHere.push(r.person.id);
  addLoadedClaim(sheet, r.claim);
}

/** Give the given people `grade` from `from` (blank: the sheet's today) together: each, in list
 *  order, as the person form would. Resolves to how many were changed. */
/** Give one person a grade from the sheet's today exactly as the person form would. */
export async function gradePerson(sheet: string, id: number, grade: Grade): Promise<void> {
  replace(sheet, await postJson<Person>(`${base(sheet)}/${id}/grade`, { grade }));
}

export async function bulkGradePeople(sheet: string, ids: number[], grade: Grade, from: string): Promise<number> {
  const r = await postJson<{ graded: number; people: Person[] }>(`${base(sheet)}/grade`, { ids, grade, from });
  for (const p of r.people) replace(sheet, p);
  return r.graded;
}

/** Hold each selected person, in list order, from a date (blank: the sheet's today) to an optional
 *  to-date (blank: no end) exactly as the row's hold does. Resolves to how many were held. */
export async function bulkHoldPeople(sheet: string, ids: number[], from: string, to: string): Promise<number> {
  const r = await postJson<{ held: number; people: Person[] }>(`${base(sheet)}/hold`, { ids, from, to });
  for (const p of r.people) replace(sheet, p);
  return r.held;
}

/** Retire each selected person, in list order, from a date (blank: the sheet's today) exactly as
 *  the row's retire does. Resolves to how many were retired. */
export async function bulkRetirePeople(sheet: string, ids: number[], date: string): Promise<number> {
  const r = await postJson<{ retired: number; people: Person[] }>(`${base(sheet)}/retire`, { ids, date });
  for (const p of r.people) replace(sheet, p);
  return r.retired;
}

/** Import people from pasted lines of name,grade,terms,contact (the last two may be blank or
 *  absent): every line is checked first, and any failing refuses the whole paste, changing no one.
 *  Otherwise, in order, a line naming a person on the sheet (by name or alias) updates them as the
 *  person form would, and any other line adds a person. Resolves to how many were added and updated. */
export async function importPeople(sheet: string, text: string): Promise<{ added: number; updated: number }> {
  const r = await postJson<{ added: number; updated: number; people: Person[] }>(`${base(sheet)}/import`, { text });
  if (people.sheet === sheet) {
    for (const p of r.people) {
      if (people.list.some((x) => x.id === p.id)) replace(sheet, p);
      else people.list.push(p);
    }
  }
  return { added: r.added, updated: r.updated };
}

/** A person's timeline: one line per dated thing about them, in date order; on one date their grade
 *  changes, then claims, then holds, then retirements, then unretirements (lines of one kind on a
 *  date in text order). Their first, undated grade is not on it. */
export function timeline(p: Person): string[] {
  const entries: [string, number, string][] = [];
  for (const g of p.grades) if (g.from !== null) entries.push([g.from, 0, `${g.from} grade ${g.grade}`]);
  for (const c of claimsOf(p.id)) entries.push([c.date, 1, `${c.date} claim ${c.amount} ${c.status}`]);
  for (const h of p.holds) entries.push([h.from, 2, h.to === null ? `${h.from} hold` : `${h.from} hold to ${h.to}`]);
  for (const r of p.retirements) {
    entries.push([r.from, 3, `${r.from} retired`]);
    entries.push([r.to, 4, `${r.to} unretired`]);
  }
  if (p.retiredFrom !== null) entries.push([p.retiredFrom, 3, `${p.retiredFrom} retired`]);
  const order = (a: string, b: string) => (a < b ? -1 : a > b ? 1 : 0);
  entries.sort((a, b) => order(a[0], b[0]) || a[1] - b[1] || order(a[2], b[2]));
  return entries.map((e) => e[2]);
}
