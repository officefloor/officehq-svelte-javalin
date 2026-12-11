import { HttpError, getJson, postJson, putJson } from './http';

export const GRADES = ['A', 'B', 'C'] as const;
export type Grade = (typeof GRADES)[number];

export interface Person {
  id: number;
  name: string;
  grade: Grade;
  /** Bumped on every save; an edit sends the version it loaded. */
  version: number;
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
