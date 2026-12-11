import type { Claim } from './claims';
import { HttpError, getJson, postJson, putJson } from './http';

export const GRADES = ['A', 'B', 'C'] as const;
export type Grade = (typeof GRADES)[number];

/** A grade a person was given, in force from `from` (YYYY-MM-DD) until the next one; the first
 *  grade they were given has `from` null: it applies from the beginning of time. */
export interface GradeFrom {
  from: string | null;
  grade: Grade;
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
  /** The sheet's today (YYYY-MM-DD) when the last statement was taken; null before the first. */
  statementDate: string | null;
  /** The date (YYYY-MM-DD) the person is retired from; null when not retired. A person with one
   *  set counts as retired at once, whatever the date. */
  retiredFrom: string | null;
  /** Whether the person is on hold: their OPEN claims then count in no live total. */
  held: boolean;
}

export interface PersonInput {
  name: string;
  grade: Grade;
  /** The date (YYYY-MM-DD) a saved grade applies from; blank for the sheet's today. */
  gradeFrom: string;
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

/** What a quick-add returns: the person it added (null when already on the sheet) and the new claim. */
export interface QuickAdded {
  added: Person | null;
  claim: Claim;
}

/**
 * Add a DRAFT claim of `amount`, dated the sheet's today, for the person named `name`, adding them
 * with grade A when the name is not on the sheet; all or nothing.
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

/** Take a statement for the person, binding their counting claims to their figures now. */
export function takeStatement(sheetId: string, id: number): Promise<StatementTaken> {
  return postJson<StatementTaken>(`${base(sheetId)}/${id}/statement`, {});
}

/** Retire the person from `from` (YYYY-MM-DD; blank for the sheet's today). */
export function retirePerson(sheetId: string, id: number, from: string): Promise<Person> {
  return postJson<Person>(`${base(sheetId)}/${id}/retire`, { from });
}

/** Put the person on hold (`held` true) or take them off it (false). */
export function holdPerson(sheetId: string, id: number, held: boolean): Promise<Person> {
  return postJson<Person>(`${base(sheetId)}/${id}/hold`, { held });
}
