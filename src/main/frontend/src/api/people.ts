import { getJson, postJson } from './http';
import type { Claim } from './claims';

export type Grade = 'A' | 'B' | 'C';
export const GRADES: Grade[] = ['A', 'B', 'C'];

export interface Person {
  id: number;
  name: string;
  grade: Grade;
  /** One more on every saved edit; an edit names the version it was loaded from. */
  version: number;
  /** Newest first. */
  claims: Claim[];
}

export interface PersonInput {
  name: string;
  grade: Grade;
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

/** Save an edit of the person as loaded at `version`. Rejects with an HttpError of status 412,
 *  whose body is the person as stored now, when someone else has saved the person since. */
export function updatePerson(sheet: string, id: number, version: number, input: PersonInput): Promise<Person> {
  return postJson<Person>(`${base(sheet)}/${id}`, { ...input, version });
}
