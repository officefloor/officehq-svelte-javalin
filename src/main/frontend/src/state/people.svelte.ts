// The people on the active sheet, in the order they were added.
import { getJson, postJson } from '../api/http';
import { claims, fetchClaims } from './claims.svelte';
import { rates, fetchRates } from './rates.svelte';

export type Grade = 'A' | 'B' | 'C';
export const GRADES: Grade[] = ['A', 'B', 'C'];

export interface Person {
  id: number;
  name: string;
  grade: Grade;
}

export const people = $state({ sheet: '', list: [] as Person[] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/people`;
}

/** Re-read the sheet's people, their claims and the rates from the store; a reply for a sheet no longer
 *  active is dropped. */
export async function loadPeople(sheet: string): Promise<void> {
  people.sheet = sheet;
  people.list = [];
  claims.sheet = sheet;
  claims.list = [];
  rates.sheet = sheet;
  rates.list = [];
  const [list, claimList, rateList] = await Promise.all([
    getJson<Person[]>(base(sheet)),
    fetchClaims(sheet),
    fetchRates(sheet),
  ]);
  if (people.sheet !== sheet) return;
  claims.list = claimList;
  rates.list = rateList;
  people.list = list;
}

export async function addPerson(name: string, grade: Grade): Promise<void> {
  const sheet = people.sheet;
  const added = await postJson<Person>(base(sheet), { name, grade });
  if (people.sheet === sheet) people.list.push(added);
}

export async function updatePerson(id: number, name: string, grade: Grade): Promise<void> {
  const sheet = people.sheet;
  const saved = await postJson<Person>(`${base(sheet)}/${id}`, { name, grade });
  if (people.sheet !== sheet) return;
  const i = people.list.findIndex((p) => p.id === id);
  if (i >= 0) people.list[i] = saved;
}
