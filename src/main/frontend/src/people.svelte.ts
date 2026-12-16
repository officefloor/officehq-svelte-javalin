// The people on the active sheet, in the order they were added.
import { getJson, postJson } from './api/http';

export type Grade = 'A' | 'B' | 'C';
export type Person = { id: number; name: string; grade: Grade };

export const GRADES: Grade[] = ['A', 'B', 'C'];

export const people = $state<{ list: Person[] }>({ list: [] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/people`;
}

function checked(name: string, grade: string): { name: string; grade: string } {
  const n = name.trim();
  if (!n) throw new Error('Enter a name.');
  if (!GRADES.includes(grade as Grade)) throw new Error('Choose a grade: A, B or C.');
  return { name: n, grade };
}

/** Re-read the sheet's people from the store. */
export async function loadPeople(sheet: string): Promise<void> {
  people.list = await getJson<Person[]>(base(sheet));
}

export async function addPerson(sheet: string, name: string, grade: string): Promise<void> {
  const created = await postJson<Person>(base(sheet), checked(name, grade));
  people.list.push(created);
}

export async function updatePerson(sheet: string, id: number, name: string, grade: string): Promise<void> {
  const saved = await postJson<Person>(`${base(sheet)}/${id}`, checked(name, grade));
  people.list = people.list.map((p) => (p.id === id ? saved : p));
}
