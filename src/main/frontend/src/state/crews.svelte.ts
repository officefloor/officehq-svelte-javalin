// The active sheet's crews, in the order added: each a name, a lead (a person of the sheet) and its
// members (other people of the sheet) in the order added. Loaded with the sheet's people
// (people.svelte.ts). A crew is also a pool under its name (pools.svelte.ts).
import { getJson, postJson } from '../api/http';
import { reloadPools } from './pools.svelte';

export interface CrewPerson {
  personId: number;
  /** The person's name when the server sent the crew. */
  name: string;
}

export interface Crew {
  name: string;
  lead: CrewPerson;
  members: CrewPerson[];
}

export const crews = $state({ sheet: '', list: [] as Crew[] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/crews`;
}

export function fetchCrews(sheet: string): Promise<Crew[]> {
  return getJson<Crew[]>(base(sheet));
}

function put(sheet: string, crew: Crew): void {
  if (crews.sheet !== sheet) return;
  const i = crews.list.findIndex((c) => c.name === crew.name);
  if (i >= 0) crews.list[i] = crew;
  else crews.list.push(crew);
}

/** Add a crew with its lead; rejects when refused (blank, the name taken, or no such lead). */
export async function addCrew(name: string, leadId: number): Promise<void> {
  const sheet = crews.sheet;
  put(sheet, await postJson<Crew>(base(sheet), { name, leadId }));
  await reloadPools();
}

/** Add a person to a crew; rejects when refused (the lead, or already in the crew). */
export async function addCrewMember(crew: string, personId: number): Promise<void> {
  const sheet = crews.sheet;
  put(sheet, await postJson<Crew>(`${base(sheet)}/${encodeURIComponent(crew)}/members`, { personId }));
  await reloadPools();
}
