// The people on the active sheet, in the order they were added. Shared reactive state.
import { getJson, postJson } from './api/http';
import { session } from './session.svelte';

export type Grade = 'A' | 'B' | 'C';
export const GRADES: Grade[] = ['A', 'B', 'C'];
export type Person = { id: number; name: string; grade: Grade };

export const people = $state({ sheet: '', list: [] as Person[] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/people`;
}

/** Re-read the people of `sheet` from the store. A reply for a sheet no longer active is dropped. */
export async function loadPeople(sheet: string): Promise<void> {
  if (people.sheet !== sheet) {
    people.sheet = sheet;
    people.list = [];
  }
  if (!sheet) return;
  const list = await getJson<Person[]>(base(sheet));
  if (session.sheet === sheet) people.list = list;
}

export async function addPerson(name: string, grade: Grade): Promise<Person> {
  const sheet = session.sheet;
  const p = await postJson<Person>(base(sheet), { name, grade }, session.user);
  if (session.sheet === sheet && !people.list.some((x) => x.id === p.id)) people.list.push(p);
  return p;
}

export async function updatePerson(id: number, name: string, grade: Grade): Promise<Person> {
  const sheet = session.sheet;
  const p = await postJson<Person>(`${base(sheet)}/${id}`, { name, grade }, session.user);
  if (session.sheet === sheet) people.list = people.list.map((x) => (x.id === p.id ? p : x));
  return p;
}
