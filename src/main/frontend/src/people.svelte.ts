// The people on the active sheet, in the order they were added. Re-read from the store whenever
// a sheet is loaded.
import { getJson, postJson, putJson } from './api/http';

export type Grade = 'A' | 'B' | 'C';
export type Person = { id: number; name: string; grade: Grade };
export const GRADES: Grade[] = ['A', 'B', 'C'];

export const people = $state<{ sheet: string | null; list: Person[] }>({ sheet: null, list: [] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/people`;
}

export async function loadPeople(sheet: string): Promise<void> {
  people.sheet = sheet;
  people.list = [];
  const list = await getJson<Person[]>(base(sheet));
  if (people.sheet === sheet) people.list = list;
}

export async function addPerson(sheet: string, name: string, grade: Grade): Promise<void> {
  const p = await postJson<Person>(base(sheet), { name, grade });
  if (people.sheet === sheet && !people.list.some((x) => x.id === p.id)) people.list.push(p);
}

export async function updatePerson(sheet: string, id: number, name: string, grade: Grade): Promise<void> {
  const p = await putJson<Person>(`${base(sheet)}/${id}`, { name, grade });
  if (people.sheet !== sheet) return;
  const i = people.list.findIndex((x) => x.id === p.id);
  if (i >= 0) people.list[i] = p;
}
