// The people on the active sheet, in the order they were added. Shared reactive state.
import { getJson, postJson, HttpError } from './api/http';
import { session } from './session.svelte';

export type Grade = 'A' | 'B' | 'C';
export const GRADES: Grade[] = ['A', 'B', 'C'];
/** A person; `version` is raised by the store on every saved edit. */
export type Person = { id: number; name: string; grade: Grade; version: number };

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

/** Thrown when the person was saved by someone else since `version` was loaded; carries the
 *  person as the store holds it now (already put in the list). */
export class StalePersonError extends Error {
  constructor(readonly current: Person) {
    super('The person was saved by someone else in the meantime');
  }
}

function replace(sheet: string, p: Person): void {
  if (session.sheet === sheet) people.list = people.list.map((x) => (x.id === p.id ? p : x));
}

/** Saves an edit made to `version` of the person; a stale version rejects with StalePersonError. */
export async function updatePerson(id: number, name: string, grade: Grade, version: number): Promise<Person> {
  const sheet = session.sheet;
  let p: Person;
  try {
    p = await postJson<Person>(`${base(sheet)}/${id}`, { name, grade, version }, session.user);
  } catch (e) {
    const body = e instanceof HttpError ? (e.body as { error?: string; person?: Person } | null) : null;
    if (e instanceof HttpError && e.status === 409 && body?.error === 'stale' && body.person) {
      replace(sheet, body.person);
      throw new StalePersonError(body.person);
    }
    throw e;
  }
  replace(sheet, p);
  return p;
}
