import type { Claim } from './claims';
import { HttpError, getJson, postJson, putJson } from './http';

/** The grades every sheet has; a sheet's own list (session.grades) adds those added to it. */
export const GRADES: readonly string[] = ['A', 'B', 'C'];
/** A grade: a code of one to three capital letters, one of the sheet's grades. */
export type Grade = string;

/** The orders a user's screen can list the people in; added is the list order itself. */
export const PEOPLE_SORT_KEYS = ['added', 'name', 'grade', 'due-total'] as const;
export type PeopleSortKey = (typeof PEOPLE_SORT_KEYS)[number];

/** A grade a person was given, in force from `from` (YYYY-MM-DD) until the next one; the first
 *  grade they were given has `from` null: it applies from the beginning of time. */
export interface GradeFrom {
  from: string | null;
  grade: Grade;
}

/** A hold on a person, from `from` to `to` (YYYY-MM-DD, both inclusive; `to` null: no end). */
export interface Hold {
  from: string;
  to: string | null;
}

export interface Person {
  id: number;
  name: string;
  /** The grade in force on the sheet's today when the store sent the person. */
  grade: Grade;
  /** Every grade the person was given: the first (from null) first, then by from-date. */
  grades: GradeFrom[];
  /** Bumped on every save; an edit sends the version it loaded. */
  version: number;
  /** How many statements were taken for the person. */
  statementCount: number;
  /** The last statement's due-total (two decimals, or "n/a"); null before the first statement. */
  statedTotal: string | null;
  /** The last statement's date (YYYY-MM-DD): the date it was taken as of, else the sheet's today
   *  when it was taken; null before the first. */
  statementDate: string | null;
  /** The date (YYYY-MM-DD) the person is retired from; null when not retired. A person with one
   *  set counts as retired at once, whatever the date; from the day it is reached (the sheet's
   *  today on or after it) their OPEN and PENDING claims leave the live totals. */
  retiredFrom: string | null;
  /** Whether the person has any hold. */
  held: boolean;
  /** The person's holds, by from-date: their claims still count in every total; a hold in force on
   *  the sheet's today only takes them out of the pools' cuts. */
  holds: Hold[];
  /** The person's own terms in days, ahead of their grade's and the sheet's; null when none. */
  terms: number | null;
  /** The person's contact, stripped and lower-cased; null when none. */
  contact: string | null;
  /** The other names the person goes by, sorted as names are compared (regardless of case). */
  aliases: string[];
  /** Whether the person's name or an alias is used on another sheet of this sheet's tree. */
  clashing: boolean;
  /** The sheet a transferred person came from; null for anyone else. */
  origin: string | null;
  /** The person's past retirements, oldest first: no claim of theirs may be dated after one's
   *  from-date and before its to-date (the day they were unretired). */
  retirements: Retirement[];
  /** The person's tags: trimmed, lower-cased, without repeats, sorted; empty when none. */
  tags: string[];
  /** The person's snapshot lines, oldest first: one per SNAPSHOT written for them when the
   *  sheet's today changed, as "<the day being left> <due-total>". */
  snapshots: string[];
  /** The person's statements still standing, oldest first by date (those a merge or transfer
   *  brought over among them), as "<statement date> <due-total>". */
  statementLines: string[];
  /** Why a steward flagged the person; null when never flagged. */
  flagReason: string | null;
  /** The last day (YYYY-MM-DD) the flag is in force: while the sheet's today is on or before it,
   *  only a steward may open a claim of the person; null when never flagged. */
  flagUntil: string | null;
  /** The user name who may approve or reject the person's PENDING claims as a steward may; null for none. */
  approver: string | null;
}

/** A past retirement: from its from-date to the day the person was unretired (both YYYY-MM-DD). */
export interface Retirement {
  from: string;
  to: string;
}

export interface PersonInput {
  name: string;
  grade: Grade;
  /** The date (YYYY-MM-DD) a saved grade applies from; blank for the sheet's today. */
  gradeFrom: string;
  /** The person's own terms in days; blank for none. Left out, a save keeps the terms they have. */
  terms?: string;
  /** The date (YYYY-MM-DD) the terms apply from, keeping those from other dates; blank for the beginning of time. */
  termsFrom?: string;
  /** The person's contact; blank for none. */
  contact: string;
  /** The person's tags, comma separated (the store trims, lower-cases and de-duplicates them); blank for none. */
  tags: string;
}

/** The person's grade in force on `date` (YYYY-MM-DD): the one with the latest from-date on or before it. */
export function gradeOn(person: Person, date: string): Grade {
  let best: GradeFrom | undefined;
  for (const g of person.grades ?? []) {
    if (g.from !== null && g.from > date) continue;
    if (best === undefined || (best.from ?? '') <= (g.from ?? '')) best = g;
  }
  return best?.grade ?? person.grade;
}

/** How the screen shows a person's name: `<name> (<grade in force on date>)`. */
export function nameWithGrade(person: Person, date: string): string {
  return `${person.name} (${gradeOn(person, date)})`;
}

function base(sheetId: string): string {
  return `/api/sheets/${encodeURIComponent(sheetId)}/people`;
}

/** Everyone on the sheet, in the order they were added. */
export function listPeople(sheetId: string): Promise<Person[]> {
  return getJson<Person[]>(base(sheetId));
}

export function addPerson(sheetId: string, input: PersonInput): Promise<Person> {
  return postJson<Person>(base(sheetId), input);
}

/** What an import returns: how many people it added and updated, and those people in the order of the lines. */
export interface ImportedPeople {
  added: number;
  updated: number;
  people: Person[];
}

/** Add or update (by name or alias) a person for every line of name,grade,terms,contact; all or nothing. */
export function importPeople(sheetId: string, text: string): Promise<ImportedPeople> {
  return postJson<ImportedPeople>(`/api/sheets/${encodeURIComponent(sheetId)}/import-people`, { text });
}

/** What a quick-add returns: the person it added (null when already on the sheet) and the new claim. */
export interface QuickAdded {
  added: Person | null;
  claim: Claim;
}

/**
 * Add a DRAFT claim of `amount`, dated the sheet's today, for the person named `name`, adding them
 * with the sheet's default grade (A while blank) when the name is not on the sheet; all or nothing.
 */
export function quickAdd(sheetId: string, input: { name: string; amount: string }): Promise<QuickAdded> {
  return postJson<QuickAdded>(`/api/sheets/${encodeURIComponent(sheetId)}/quick-add`, input);
}

/** A save refused because someone else saved the person since the editor loaded `version`. */
export class StaleEditError extends Error {
  constructor(readonly current: Person) {
    super('Someone else has saved this person since it was opened');
  }
}

/** Save the person, as of the `version` the editor loaded; rejects with StaleEditError when stale. */
export async function updatePerson(sheetId: string, id: number, input: PersonInput, version: number): Promise<Person> {
  try {
    return await putJson<Person>(`${base(sheetId)}/${id}`, { ...input, version });
  } catch (e) {
    if (e instanceof HttpError && e.status === 412) {
      const current = (e.body as { current?: Person } | undefined)?.current;
      if (current) throw new StaleEditError(current);
    }
    throw e;
  }
}

/** What taking a statement returns: the person as they now show, and their claims, newest first. */
export interface StatementTaken {
  person: Person;
  claims: Claim[];
}

/**
 * Take a statement for the person, binding their counting claims to their figures now, or, given
 * `asOf` (YYYY-MM-DD, on or before the sheet's today), to their figures as they stood at its end.
 */
export function takeStatement(sheetId: string, id: number, asOf = ''): Promise<StatementTaken> {
  return postJson<StatementTaken>(`${base(sheetId)}/${id}/statement`, asOf === '' ? {} : { asOf });
}

/** Cancel the person's last statement (a steward only); the claims it bound are live again. */
export function cancelStatement(sheetId: string, id: number): Promise<StatementTaken> {
  return postJson<StatementTaken>(`${base(sheetId)}/${id}/statement/cancel`, {});
}

/** Swap the person with the one above (`up`) or below (`down`) them; answers everyone in the new order. */
export function movePerson(sheetId: string, id: number, direction: 'up' | 'down'): Promise<Person[]> {
  return postJson<Person[]>(`${base(sheetId)}/${id}/move`, { direction });
}

/** Retire the person from `from` (YYYY-MM-DD; blank for the sheet's today). */
export function retirePerson(sheetId: string, id: number, from: string): Promise<Person> {
  return postJson<Person>(`${base(sheetId)}/${id}/retire`, { from });
}

/** Whether a hold covers `date` (YYYY-MM-DD). */
export function holdCovers(hold: Hold, date: string): boolean {
  return hold.from <= date && (hold.to === null || date <= hold.to);
}

/** Add a hold on the person from `from` (blank: the sheet's today) to `to` (blank: no end). */
export function holdPerson(sheetId: string, id: number, from: string, to: string): Promise<Person> {
  return postJson<Person>(`${base(sheetId)}/${id}/hold`, { from, to });
}

/** What a bulk grade returns: how many people were changed, and each as they now show. */
export interface BulkGraded {
  changed: number;
  people: Person[];
}

/** Give each of the people `grade` from `from` (YYYY-MM-DD; blank for the sheet's today), in list order. */
export function bulkGradePeople(sheetId: string, ids: number[], grade: Grade, from: string): Promise<BulkGraded> {
  return postJson<BulkGraded>(`${base(sheetId)}/grade`, { ids, grade, from });
}

/** Flag the person with a reason until a date (YYYY-MM-DD; blank for the sheet's today); only a
 *  steward may, and a blank reason is refused. */
export function flagPerson(sheetId: string, id: number, reason: string, until: string): Promise<Person> {
  return postJson<Person>(`${base(sheetId)}/${id}/flag`, { reason, until });
}

/** Set the person's approver (a user name; blank clears it). */
export function setPersonApprover(sheetId: string, id: number, user: string): Promise<Person> {
  return postJson<Person>(`${base(sheetId)}/${id}/approver`, { user });
}

/** Unretire a retired person on the sheet's today; anyone not retired is refused. */
export function unretirePerson(sheetId: string, id: number): Promise<Person> {
  return postJson<Person>(`${base(sheetId)}/${id}/unretire`, {});
}

/** What a bulk retire returns: how many people were retired, and each as they now show. */
export interface BulkRetired {
  retired: number;
  people: Person[];
}

/** Retire each of the people from `from` (YYYY-MM-DD; blank for the sheet's today), in list order. */
export function bulkRetirePeople(sheetId: string, ids: number[], from: string): Promise<BulkRetired> {
  return postJson<BulkRetired>(`${base(sheetId)}/retire`, { ids, from });
}

/** What a bulk hold returns: how many people were held, and each as they now show. */
export interface BulkHeld {
  held: number;
  people: Person[];
}

/** Hold each of the people from `from` (blank for the sheet's today) to `to` (blank for no end), in list order. */
export function bulkHoldPeople(sheetId: string, ids: number[], from: string, to: string): Promise<BulkHeld> {
  return postJson<BulkHeld>(`${base(sheetId)}/hold`, { ids, from, to });
}

/** Give the person an alias: another name they go by, unique among the sheet's names and aliases. */
export function addAlias(sheetId: string, id: number, alias: string): Promise<Person> {
  return postJson<Person>(`${base(sheetId)}/${id}/aliases`, { alias });
}

/** Merge the person into another (a steward only): their claims, aliases, patrons and pools move to the other, and they leave the sheet. */
export function mergePerson(sheetId: string, id: number, into: number): Promise<void> {
  return postJson<void>(`${base(sheetId)}/${id}/merge`, { into });
}

/**
 * Undo the last merge into the person (only whoever made it, on the sheet's today it was made): the
 * merged person is back at the end of the list with the claims that came from them and their own aliases.
 */
export function undoMerge(sheetId: string, id: number): Promise<void> {
  return postJson<void>(`${base(sheetId)}/${id}/merge-undo`, {});
}

/**
 * Transfer the person to another sheet by id (a steward only): they arrive there with their grades,
 * terms, contact, aliases and claims, and leave this sheet. One whose name or alias is already a
 * person's there is merged into that person instead, as a merge does.
 */
export function transferPerson(sheetId: string, id: number, to: string): Promise<void> {
  return postJson<void>(`${base(sheetId)}/${id}/transfer`, { to });
}

/**
 * Undo the transfer that brought the person to this sheet (a steward only, on the sheet's today they
 * arrived): they are transferred back to the sheet they came from.
 */
export function undoTransfer(sheetId: string, id: number): Promise<void> {
  return postJson<void>(`${base(sheetId)}/${id}/transfer-undo`, {});
}
