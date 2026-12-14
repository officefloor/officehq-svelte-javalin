// The active sheet's crews, in the order added, each with a lead and members (people of the sheet).
// Re-read whenever a sheet is loaded.
import { getJson, postJson } from './api/http';
import { people } from './people.svelte';
import { personDueCents } from './figures.svelte';
import { refreshPools } from './pools.svelte';

export type CrewMember = { personId: number; name: string };
/** leadId is null once the lead has left the sheet (lead is then blank). */
export type Crew = { name: string; leadId: number | null; lead: string; members: CrewMember[] };

export const crews = $state<{ sheet: string | null; list: Crew[] }>({ sheet: null, list: [] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}`;
}

export async function loadCrews(sheet: string): Promise<void> {
  crews.sheet = sheet;
  crews.list = [];
  const list = await getJson<Crew[]>(`${base(sheet)}/crews`);
  if (crews.sheet === sheet) crews.list = list;
}

/** Re-reads the sheet's crews in place, after a change the server applied to the people in them. */
export async function refreshCrews(sheet: string): Promise<void> {
  const list = await getJson<Crew[]>(`${base(sheet)}/crews`);
  if (crews.sheet === sheet) crews.list = list;
}

function replace(sheet: string, w: Crew): void {
  if (crews.sheet !== sheet) return;
  const i = crews.list.findIndex((x) => x.name === w.name);
  crews.list = i < 0 ? [...crews.list, w] : crews.list.map((x, j) => (j === i ? w : x));
}

/** Adds a crew led by a person; a blank name, or one already used by a crew or a pool, is refused.
 *  The crew is also a pool, so the pools are re-read. */
export async function addCrew(sheet: string, name: string, leadId: number): Promise<void> {
  replace(sheet, await postJson<Crew>(`${base(sheet)}/crews`, { name, leadId }));
  await refreshPools(sheet);
}

/** Adds a person to a crew; the lead, or a person already in it, is refused. The crew's pool shares
 *  change with it, so the pools are re-read. */
export async function addCrewMember(sheet: string, crew: string, personId: number): Promise<void> {
  replace(sheet, await postJson<Crew>(`${base(sheet)}/crew-members`, { crew, personId }));
  await refreshPools(sheet);
}

/** A person's name as the people list shows it now, else as the crew was read. */
export function nameOf(personId: number | null, fallback: string): string {
  return people.list.find((p) => p.id === personId)?.name ?? fallback;
}

/** A crew's due-total in cents: its lead's and members' due-totals added up, n/a skipped. */
export function crewDueCents(w: Crew): number {
  let sum = 0;
  for (const id of [w.leadId, ...w.members.map((m) => m.personId)]) {
    if (id === null) continue;
    const p = people.list.find((x) => x.id === id);
    const due = p === undefined ? null : personDueCents(p);
    if (due !== null) sum += due;
  }
  return sum;
}

/** The people a user's own person (the person named as the user) sees with them: that person, and the
 *  lead and members of every crew they lead or belong to. Empty when no person has the user's name. */
export function crewmateIds(user: string): Set<number> {
  const ids = new Set<number>();
  const own = people.list.filter((p) => p.name === user).map((p) => p.id);
  for (const id of own) ids.add(id);
  for (const w of crews.list) {
    const inCrew = [w.leadId, ...w.members.map((m) => m.personId)];
    if (!own.some((id) => inCrew.includes(id))) continue;
    for (const id of inCrew) if (id !== null) ids.add(id);
  }
  return ids;
}
