import { getJson, postJson } from './http';
import type { Claim } from './claims';

export type Grade = 'A' | 'B' | 'C';
export const GRADES: Grade[] = ['A', 'B', 'C'];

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
  /** The date the person is retired from (YYYY-MM-DD); null when not retired. Any date set counts
   *  as retired at once. */
  retiredFrom: string | null;
  /** Whether the person is on hold: while held, their OPEN and PENDING claims count in no live total. */
  held: boolean;
  /** The ids of the people on the sheet the person has named as their patrons. */
  patrons: number[];
}

/** The person's claims that count in the live totals: OPEN, PENDING and SETTLED ones, but only the SETTLED
 *  ones while the person is on hold. */
export function liveClaims(p: Person): Claim[] {
  return p.held ? p.claims.filter((c) => c.status === 'SETTLED') : p.claims;
}

export interface PersonInput {
  name: string;
  grade: Grade;
}

/** An edit: the grade is recorded from `gradeFrom` (blank: the sheet's today), unless the grade is
 *  left as the row showed it with `gradeFrom` blank. */
export interface PersonEdit extends PersonInput {
  gradeFrom: string;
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

/** Take a statement for the person: records their due-total now and binds their counting claims to
 *  their figures; answers the person as it now is. */
export function takeStatement(sheet: string, id: number): Promise<Person> {
  return postJson<Person>(`${base(sheet)}/${id}/statement`, {});
}

/** Save an edit of the person as loaded at `version`. Rejects with an HttpError of status 412,
 *  whose body is the person as stored now, when someone else has saved the person since. */
export function updatePerson(sheet: string, id: number, version: number, input: PersonEdit): Promise<Person> {
  return postJson<Person>(`${base(sheet)}/${id}`, { ...input, version });
}

/** Retire the person from a date (blank for the sheet's today); answers the person as it now is. */
export function retirePerson(sheet: string, id: number, from: string): Promise<Person> {
  return postJson<Person>(`${base(sheet)}/${id}/retire`, { from });
}

/** Put the person on hold (true) or take them off it (false); answers the person as it now is. */
export function holdPerson(sheet: string, id: number, held: boolean): Promise<Person> {
  return postJson<Person>(`${base(sheet)}/${id}/hold`, { held });
}

/** Name another person on the sheet as the person's patron; answers the person as it now is.
 *  Refused (422) for the person themselves, (409) for someone already their patron. */
export function addPatron(sheet: string, id: number, patronId: number): Promise<Person> {
  return postJson<Person>(`${base(sheet)}/${id}/patrons`, { patronId });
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

/** A steward moves a DRAFT, OPEN or PENDING claim to another person on the sheet. Answers both
 *  people as they now are: the claim's old person, then its new one (the claim listed first). */
export function reassignClaim(sheet: string, claimId: number, personId: number): Promise<Person[]> {
  return postJson<Person[]>(`/api/sheets/${encodeURIComponent(sheet)}/claims/${claimId}/reassign`, { personId });
}
