// The active sheet's crews: each has a unique name, a lead chosen from the people, and members,
// other people of the sheet. A crew's due-total is the lead's and the members' due-totals added
// up, a due-total of n/a skipped. A crew is also a pool (see crewPool in pools.svelte.ts); a crew
// and a pool never share a name.
import { getJson, postJson } from './api/http';
import { people, shownName, type Person } from './people.svelte';
import { personDue } from './rates.svelte';
import { pools } from './pools.svelte';

/** addedOn: the sheet's today the member was added on (null when not recorded: always there). */
export type CrewMember = { personId: number; name: string; addedOn?: string | null };
/** addedOn: the sheet's today the crew was added on (null when not recorded: always there). */
export type Crew = { id: number; name: string; leadId: number | null; lead: string; members: CrewMember[]; addedOn?: string | null };

export const crews = $state<{ list: Crew[] }>({ list: [] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/crews`;
}

export async function loadCrews(sheet: string): Promise<void> {
  crews.list = await getJson<Crew[]>(base(sheet));
}

export function clearCrews(): void {
  crews.list = [];
}

/** Add a crew (name trimmed) with a lead; a blank name, or one already used, is refused. */
export async function addCrew(sheet: string, name: string, leadId: number | null): Promise<void> {
  const value = name.trim();
  if (!value) throw new Error("Enter the crew's name.");
  if (crews.list.some((c) => c.name === value)) throw new Error(`There is already a crew named ${value}.`);
  if (pools.list.some((p) => p.name === value)) throw new Error(`There is already a pool named ${value}.`);
  if (leadId === null) throw new Error("Choose the crew's lead.");
  crews.list = await postJson<Crew[]>(base(sheet), { name: value, leadId });
}

/** Add a person to a crew; the lead, or a person already in the crew, is refused. */
export async function addCrewMember(sheet: string, crew: Crew, personId: number | null): Promise<void> {
  if (personId === null) throw new Error('Choose the person to add.');
  if (personId === crew.leadId) throw new Error(`${personName(personId, crew.lead)} leads the crew ${crew.name}.`);
  if (crew.members.some((m) => m.personId === personId)) throw new Error('That person is already in the crew.');
  crews.list = await postJson<Crew[]>(`${base(sheet)}/${crew.id}/members`, { personId });
}

/** The person's name as the sheet shows it now, or the given one when they are not listed. */
export function personName(id: number | null, fallback: string): string {
  if (id === null) return fallback;
  return people.list.find((p) => p.id === id)?.name ?? fallback;
}

/** The person shown as <name> (<grade in force today>); the plain fallback when they are not on the sheet. */
export function shownPersonName(id: number | null, fallback: string): string {
  const p = id === null ? undefined : people.list.find((x) => x.id === id);
  return p === undefined ? fallback : shownName(p);
}

/** The crew's due-total in cents: the lead's and the members' due-totals added up, n/a skipped. */
export function crewDueCents(crew: Crew, today: string | null): number {
  const ids = [crew.leadId, ...crew.members.map((m) => m.personId)];
  return ids
    .map((id) => people.list.find((p) => p.id === id))
    .filter((p): p is Person => p !== undefined)
    .reduce((sum, p) => sum + (personDue(p, today) ?? 0), 0);
}

/**
 * The ids of the people a restricted user may see on the people list: each person with the user's
 * name, and the lead and members of every crew such a person leads or belongs to.
 */
export function crewmateIds(user: string | null): Set<number> {
  const own = people.list.filter((p) => p.name === user).map((p) => p.id);
  const ids = new Set<number>(own);
  for (const crew of crews.list) {
    const crewIds = [crew.leadId, ...crew.members.map((m) => m.personId)].filter((id): id is number => id !== null);
    if (crewIds.some((id) => own.includes(id))) crewIds.forEach((id) => ids.add(id));
  }
  return ids;
}
