import { getJson, postJson, putJson } from './http';

export const GRADES = ['A', 'B', 'C'] as const;
export type Grade = (typeof GRADES)[number];

export interface Person {
  id: number;
  name: string;
  grade: Grade;
}

export interface PersonInput {
  name: string;
  grade: Grade;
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

export function updatePerson(sheetId: string, id: number, input: PersonInput): Promise<Person> {
  return putJson<Person>(`${base(sheetId)}/${id}`, input);
}
