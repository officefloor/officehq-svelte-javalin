// The people on the active sheet, in list order: by their position, new people at the end.
import { getJson, postJson } from './api/http';
import { session } from './session.svelte';
import { loadClaims, claims, type Claim, type Hold } from './claims.svelte';
import { loadPools } from './pools.svelte';
import { loadPeriods } from './periods.svelte';

export type { Hold };

/** A grade: A, B, C, or a code of one to three capital letters added to the sheet. */
export type Grade = string;
/** The grades every sheet has. */
export const BUILT_IN_GRADES: readonly Grade[] = ['A', 'B', 'C'];
/** The active sheet's grades in grade order (A, B, C, then those added); kept by `grades.svelte.ts`. */
export const GRADES = $state<Grade[]>([...BUILT_IN_GRADES]);

/** A grade a person was given, from a date (YYYY-MM-DD); the first one they were given has no
 *  from-date (null) and applies from the beginning of time. */
export type GradeFrom = { grade: Grade; from: string | null };

/** A person's statements: how many, the last one's due-total (two decimals or n/a) and date, and a line per
 *  statement still standing, oldest first: "<statement date> <due-total>". */
export type Statements = { count: number; dueTotal: string | null; date: string | null; lines?: string[] };

/** A person; `retiredFrom` is the date they are retired from, null when they are not retired. A person
 *  with a retirement date counts as retired at once, whatever the date. */
/** `grade` is the grade in force on the sheet's today when the person was read; `grades` all their
 *  grades, oldest from-date first (the first one with none). */
export type Person = { id: number; name: string; grade: Grade; grades: GradeFrom[]; version: number; statements: Statements;
  retiredFrom: string | null;
  /** Whether the person has any hold. */
  held: boolean;
  /** The person's holds, in the order they were added: their OPEN claims dated within one count in no
   *  live total, unless a statement binds them. */
  holds: Hold[];
  /** The ids of the people on the sheet the person has named as their patrons. */
  patrons: number[];
  /** Whether the signed-in user watches the person. */
  watched: boolean;
  /** The person's own terms in days in force on the sheet's today, ahead of their grade's and the sheet's; null when they have none. */
  terms: string | null;
  /** The person's contact, trimmed and lower-cased; null when they have none. */
  contact: string | null;
  /** The person's tags, sorted and comma separated ('' for none); null (or absent) in a reply that does not report them. */
  tags?: string | null;
  /** The person's aliases, sorted as names are compared: other names they are found by. */
  aliases: string[];
  /** Whether the person's name or an alias is used on another sheet of the sheet's tree (its ancestors and
   *  descendants): every edit through the person form is refused until they are renamed clear of it. */
  clashing: boolean;
  /** The sheet the person was transferred from (their last transfer); null when they were never transferred. */
  origin: string | null;
  /** The person's past retirements, oldest first: each from the date they were retired from to the
   *  sheet's today when they were unretired. A claim dated strictly within one is refused. */
  retirements: Retirement[];
  /** The person's snapshot lines, oldest first: one per SNAPSHOT written for them when the sheet's
   *  today changed, as "<the day being left> <due-total>"; absent in a reply that does not report them. */
  snapshots?: string[];
  /** The person's timeline, one line per dated thing about them in date order (on one date: grade changes,
   *  claims, holds, retirements, unretirements), as "<date> grade <grade>", "<date> claim <amount> <status>",
   *  "<date> hold [to <date>]", "<date> retired", "<date> unretired"; absent in a reply that does not report it. */
  timeline?: string[];
  /** The reason of the person's flag while the sheet's today (when the person was read) is on or before
   *  its until date; '' (or absent) when no flag is in force. While one is, only a steward opens their claims. */
  flag?: string;
  /** The user who may approve or reject the person's PENDING claims as a steward may; '' (or absent) for none. */
  approver?: string };

/** Set the user who may approve or reject the person's PENDING claims (blank: none). */
export async function setApprover(id: number, approver: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ approver: string }>(`/api/people/${id}/approver`, { sheet, user: session.user, approver });
  if (people.sheet !== sheet) return;
  const p = people.list.find((x) => x.id === id);
  if (p) p.approver = r.approver;
}

/** A past retirement: retired from `from`, unretired on `to`. */
export type Retirement = { from: string; to: string };

/** Whether the list shows retired people: a setting of the screen, off when it is first opened and
 *  kept when a sheet is loaded. */
export const view = $state<{ showRetired: boolean; sortBy: SortKey }>({ showRetired: false, sortBy: 'added' });

/** What the list is sorted by on this user's screen: list order ('added'), name, grade in force on the
 *  sheet's today, or due-total (n/a last). Only what the screen shows; equal keys keep list order. */
export type SortKey = 'added' | 'name' | 'grade' | 'due-total';
export const SORT_KEYS: SortKey[] = ['added', 'name', 'grade', 'due-total'];

// `addedHere`: the people this screen has just added by a quick add, which a restricted user still sees on the list
// until the people are next re-read from the store.
export const people = $state<{ sheet: string | null; list: Person[]; addedHere: number[] }>({ sheet: null, list: [], addedHere: [] });

/** Re-read the people of `sheet` from the store; a reply for a sheet no longer active is dropped. */
export async function loadPeople(sheet: string): Promise<void> {
  if (people.sheet !== sheet) {
    people.sheet = sheet;
    people.list = [];
    people.addedHere = [];
  }
  const list = await getJson<Person[]>(`/api/sheets/${encodeURIComponent(sheet)}/people?user=${encodeURIComponent(session.user ?? '')}`);
  if (session.sheet === sheet) {
    people.sheet = sheet;
    people.list = list;
    people.addedHere = [];
  }
}

/** Add a person with their own `terms` in days (blank: none) from `termsFrom` (blank: the beginning of
 *  time) and `contact` (blank: none). */
export async function addPerson(name: string, grade: Grade, terms: string, termsFrom: string, contact: string, tags: string): Promise<void> {
  const sheet = session.sheet;
  const p = await postJson<Person>('/api/people', { sheet, user: session.user, name, grade, terms, termsFrom, contact, tags });
  if (people.sheet === sheet) people.list.push(p);
}

/** Save the person as edited from `version`, the version the editor loaded, recording `grade` from
 *  `gradeFrom` (blank: the sheet's today); refused with a 412 HttpError when someone else has saved
 *  them since. */
export async function updatePerson(id: number, version: number, name: string, grade: Grade, gradeFrom: string, terms: string,
    termsFrom: string, contact: string, tags: string): Promise<void> {
  const sheet = session.sheet;
  const p = await postJson<Person>(`/api/people/${id}`, { sheet, user: session.user, name, grade, version, gradeFrom, terms, termsFrom, contact, tags });
  if (people.sheet === sheet) {
    const i = people.list.findIndex((x) => x.id === id);
    if (i >= 0) people.list[i] = p;
  }
}

/** Take a statement for the person: their counting claims are bound to their figures now — or, with an
 *  `asof` date (on or before the sheet's today), to their figures as they stood at the end of that date —
 *  so the sheet's claims are re-read along with the person's statement summary. A refused one rejects. */
export async function takeStatement(id: number, asof = ''): Promise<void> {
  const sheet = session.sheet;
  const st = await postJson<Statements>(`/api/people/${id}/statement`, { sheet, user: session.user, asof: asof.trim() });
  if (people.sheet !== sheet || !sheet) return;
  await loadClaims(sheet);
  const p = people.list.find((x) => x.id === id);
  if (p) p.statements = st;
}

/** Cancel the person's last statement (a steward only): the claims it bound become live again, so
 *  the sheet's claims are re-read along with the person's statement summary. */
export async function cancelStatement(id: number): Promise<void> {
  const sheet = session.sheet;
  const st = await postJson<Statements>(`/api/people/${id}/unstate`, { sheet, user: session.user });
  if (people.sheet !== sheet || !sheet) return;
  await loadClaims(sheet);
  const p = people.list.find((x) => x.id === id);
  if (p) p.statements = st;
}

/** Quick-add: a DRAFT claim of `amount`, dated the sheet's today with an empty note, for the person
 *  named `name` (matched without regard to case); a name not on the sheet adds the person with grade A
 *  first. One change in the store: a refusal (rejects) adds neither. */
export async function quickAdd(name: string, amount: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ person: Person; personAdded: boolean; claim: Claim }>('/api/quick-add',
    { sheet, user: session.user, name, amount });
  if (people.sheet === sheet) {
    if (!people.list.some((p) => p.id === r.person.id)) people.list.push(r.person);
    if (r.personAdded) people.addedHere.push(r.person.id);
  }
  if (claims.sheet === sheet) claims.list.unshift(r.claim);
}

/** Flag the person with `reason` until `until` (blank: the sheet's today); refused (rejects) for anyone
 *  but a steward, a blank reason or a malformed date. */
export async function flagPerson(id: number, reason: string, until: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ flag: string }>(`/api/people/${id}/flag`, { sheet, user: session.user, reason, until });
  if (people.sheet !== sheet) return;
  const p = people.list.find((x) => x.id === id);
  if (p) p.flag = r.flag;
}

/** Add a hold on the person from `from` (blank: the sheet's today) to `to` (blank: open-ended);
 *  refused (rejects) for a malformed date or a to-date before the from-date. */
export async function addHold(id: number, from: string, to: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ held: boolean; holds: Hold[] }>(`/api/people/${id}/hold`, { sheet, user: session.user, from, to });
  if (people.sheet !== sheet) return;
  const p = people.list.find((x) => x.id === id);
  if (p) {
    p.held = r.held;
    p.holds = r.holds;
  }
}

/** Retire the person from `date` (blank: the sheet's today); refused (rejects) when already retired. */
export async function retirePerson(id: number, date: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ retiredFrom: string }>(`/api/people/${id}/retire`, { sheet, user: session.user, date });
  if (people.sheet !== sheet) return;
  const p = people.list.find((x) => x.id === id);
  if (p) p.retiredFrom = r.retiredFrom;
}

/** Unretire the person: they are no longer retired, their retirement kept as a past one (to the
 *  sheet's today); refused (rejects) for anyone not retired. */
export async function unretirePerson(id: number): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ retirements: Retirement[] }>(`/api/people/${id}/unretire`, { sheet, user: session.user });
  if (people.sheet !== sheet) return;
  const p = people.list.find((x) => x.id === id);
  if (p) {
    p.retiredFrom = null;
    p.retirements = r.retirements;
  }
}

/** Move the person `up` or `down` the list, swapping them with their neighbour; refused (rejects) for
 *  the top person moving up or the bottom one moving down. The sheet's people are re-read in their new order. */
export async function movePerson(id: number, direction: 'up' | 'down'): Promise<void> {
  const sheet = session.sheet;
  await postJson<{ position: number }>(`/api/people/${id}/move`, { sheet, user: session.user, direction });
  if (people.sheet === sheet && sheet) await loadPeople(sheet);
}

/** Name `patronId` as a patron of the person; refused (rejects) when it is the person themselves or
 *  already one of their patrons. */
export async function addPatron(id: number, patronId: number): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ patrons: number[] }>(`/api/people/${id}/patrons`, { sheet, user: session.user, patron: patronId });
  if (people.sheet !== sheet) return;
  const p = people.list.find((x) => x.id === id);
  if (p) p.patrons = r.patrons;
}

/** Start (`on`) or stop the signed-in user watching the person; refused (rejects) when they already
 *  do (or already do not). */
export async function watchPerson(id: number, on: boolean): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ watched: boolean }>(`/api/people/${id}/watch`, { sheet, user: session.user, on });
  if (people.sheet !== sheet) return;
  const p = people.list.find((x) => x.id === id);
  if (p) p.watched = r.watched;
}

/** Give the person `grade` from the sheet's today, as the person form would; a refusal rejects. The
 *  sheet's people and claims are re-read, since dues move with grades. */
export async function gradePerson(id: number, grade: Grade): Promise<void> {
  const sheet = session.sheet;
  await postJson<{ grade: Grade }>(`/api/people/${id}/grade`, { sheet, user: session.user, grade });
  if (people.sheet === sheet && sheet) await Promise.all([loadPeople(sheet), loadClaims(sheet)]);
}

/** Give the people `ids` `grade` from `from` (blank: the sheet's today), each as the person form would;
 *  all or none: a refusal rejects. The sheet's people and claims are re-read, since dues move with grades.
 *  Resolves to how many were changed. */
export async function bulkGrade(ids: number[], grade: Grade, from: string): Promise<number> {
  const sheet = session.sheet;
  const r = await postJson<{ graded: number }>('/api/people/bulk-grade', { sheet, user: session.user, ids, grade, from });
  if (people.sheet === sheet && sheet) await Promise.all([loadPeople(sheet), loadClaims(sheet)]);
  return r.graded;
}

/** Retire the people `ids` from `date` (blank: the sheet's today), in list order, each as the row's
 *  retire would; all or none: a refusal rejects. The sheet's people and claims are re-read, since
 *  retirement moves the totals. Resolves to how many were retired. */
export async function bulkRetire(ids: number[], date: string): Promise<number> {
  const sheet = session.sheet;
  const r = await postJson<{ retired: number }>('/api/people/bulk-retire', { sheet, user: session.user, ids, date });
  if (people.sheet === sheet && sheet) await Promise.all([loadPeople(sheet), loadClaims(sheet)]);
  return r.retired;
}

/** Hold the people `ids` from `from` (blank: the sheet's today) to `to` (blank: open-ended), in list
 *  order, each as the row's hold would; all or none: a refusal rejects. The sheet's people and claims
 *  are re-read, since holds move the totals. Resolves to how many were held. */
export async function bulkHold(ids: number[], from: string, to: string): Promise<number> {
  const sheet = session.sheet;
  const r = await postJson<{ held: number }>('/api/people/bulk-hold', { sheet, user: session.user, ids, from, to });
  if (people.sheet === sheet && sheet) await Promise.all([loadPeople(sheet), loadClaims(sheet)]);
  return r.held;
}

/** Add an alias to the person; refused (rejects) when blank or equal, as names are compared, to any
 *  name or alias on the sheet. */
export async function addAlias(id: number, alias: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ aliases: string[] }>(`/api/people/${id}/aliases`, { sheet, user: session.user, alias });
  if (people.sheet !== sheet) return;
  const p = people.list.find((x) => x.id === id);
  if (p) p.aliases = r.aliases;
}

/** Merge the person into `intoId` (a steward only): their claims, aliases, patrons and pool memberships
 *  move to the other and they leave the sheet, so the sheet's people, claims, pools and periods are
 *  re-read. Refused (rejects) for the same person, either retired, or anyone but a steward. */
export async function mergePerson(id: number, intoId: number): Promise<void> {
  const sheet = session.sheet;
  await postJson<unknown>(`/api/people/${id}/merge`, { sheet, user: session.user, into: intoId });
  if (people.sheet !== sheet || !sheet) return;
  await Promise.all([loadPeople(sheet), loadClaims(sheet), loadPools(sheet), loadPeriods(sheet)]);
}

/** Transfer the person to sheet `toSheet` (a steward only): they arrive there with their grades, terms,
 *  contact, aliases and claims, and leave this sheet, so the sheet's people, claims, pools and periods are
 *  re-read. Refused (rejects) for a retired person, this sheet's own id, a name, alias or contact already
 *  on the other sheet or another sheet of its tree, or anyone but a steward. A sheet id never used starts empty. */
export async function transferPerson(id: number, toSheet: string): Promise<void> {
  const sheet = session.sheet;
  await postJson<unknown>(`/api/people/${id}/transfer`, { sheet, user: session.user, to: toSheet });
  if (people.sheet !== sheet || !sheet) return;
  await Promise.all([loadPeople(sheet), loadClaims(sheet), loadPools(sheet), loadPeriods(sheet)]);
}

/** Undo the transfer that brought the person to this sheet (a steward only, on the sheet-today they
 *  arrived): they are transferred back to the sheet they came from, so the sheet's people, claims, pools
 *  and periods are re-read. Refused (rejects) on a later day, for anyone but a steward, or for a person
 *  who did not arrive by transfer. */
export async function undoTransfer(id: number): Promise<void> {
  const sheet = session.sheet;
  await postJson<unknown>(`/api/people/${id}/transfer-undo`, { sheet, user: session.user });
  if (people.sheet !== sheet || !sheet) return;
  await Promise.all([loadPeople(sheet), loadClaims(sheet), loadPools(sheet), loadPeriods(sheet)]);
}

/** Undo the last merge into the person (the steward who made it, on the sheet-today it was made): the
 *  merged person is back at the end of the list with the claims that came from them and their own aliases,
 *  so the sheet's people, claims, pools and periods are re-read. Refused (rejects) on a later day, for
 *  anyone else, or for a person with no merge to undo. */
export async function undoMerge(id: number): Promise<void> {
  const sheet = session.sheet;
  await postJson<unknown>(`/api/people/${id}/merge-undo`, { sheet, user: session.user });
  if (people.sheet !== sheet || !sheet) return;
  await Promise.all([loadPeople(sheet), loadClaims(sheet), loadPools(sheet), loadPeriods(sheet)]);
}

/** Import pasted lines of name,grade[,terms[,contact]]: a line naming someone on the sheet (by name or
 *  alias) updates them as the person form would, any other adds a person; all or none: a refusal
 *  rejects. The sheet's people are re-read. Resolves to how many were added and how many updated. */
export async function importPeople(text: string): Promise<{ added: number; updated: number }> {
  const sheet = session.sheet;
  const r = await postJson<{ added: number; updated: number }>('/api/people/import', { sheet, user: session.user, text });
  if (people.sheet === sheet && sheet) await loadPeople(sheet);
  return { added: r.added, updated: r.updated };
}

/** A person's tags as a list ([] for none). */
export function personTagsOf(p: Person): string[] {
  return p.tags ? p.tags.split(',') : [];
}
