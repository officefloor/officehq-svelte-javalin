// The people on the active sheet, in the order they were added.
import { getJson, postJson } from './api/http';
import { session } from './session.svelte';

export type Grade = 'A' | 'B' | 'C';
export const GRADES: Grade[] = ['A', 'B', 'C'];

export type Person = { id: number; name: string; grade: Grade; version: number };

export const people = $state<{ sheet: string | null; list: Person[] }>({ sheet: null, list: [] });

/** Re-read the people of `sheet` from the store; a reply for a sheet no longer active is dropped. */
export async function loadPeople(sheet: string): Promise<void> {
  if (people.sheet !== sheet) {
    people.sheet = sheet;
    people.list = [];
  }
  const list = await getJson<Person[]>(`/api/sheets/${encodeURIComponent(sheet)}/people`);
  if (session.sheet === sheet) {
    people.sheet = sheet;
    people.list = list;
  }
}

export async function addPerson(name: string, grade: Grade): Promise<void> {
  const sheet = session.sheet;
  const p = await postJson<Person>('/api/people', { sheet, user: session.user, name, grade });
  if (people.sheet === sheet) people.list.push(p);
}

/** Save the person as edited from `version`, the version the editor loaded; refused with a 412
 *  HttpError when someone else has saved them since. */
export async function updatePerson(id: number, version: number, name: string, grade: Grade): Promise<void> {
  const sheet = session.sheet;
  const p = await postJson<Person>(`/api/people/${id}`, { sheet, user: session.user, name, grade, version });
  if (people.sheet === sheet) {
    const i = people.list.findIndex((x) => x.id === id);
    if (i >= 0) people.list[i] = p;
  }
}
