// The active sheet's crews, in the order they were added. A crew has a unique name, a lead (a person of the
// sheet) and members: other people of the sheet, each in the crew at most once; the lead is never a member.
// A crew is also a pool of the same name (no pool and crew share a name), so the pools are re-read when a crew changes.
import { getJson, postJson } from './api/http';
import { session } from './session.svelte';
import { people } from './people.svelte';
import { dueTotalOf } from './totals.svelte';
import { loadPools } from './pools.svelte';

export type CrewMember = { personId: number; name: string };
/** `leadId` and `lead` are null for a crew whose lead has left the sheet. */
export type Crew = { name: string; leadId: number | null; lead: string | null; members: CrewMember[] };

export const crews = $state<{ sheet: string | null; list: Crew[] }>({ sheet: null, list: [] });

/** Re-read the crews of `sheet` from the store; a reply for a sheet no longer active is dropped. */
export async function loadCrews(sheet: string): Promise<void> {
  if (crews.sheet !== sheet) {
    crews.sheet = sheet;
    crews.list = [];
  }
  const list = await getJson<Crew[]>(`/api/sheets/${encodeURIComponent(sheet)}/crews`);
  if (session.sheet === sheet) {
    crews.sheet = sheet;
    crews.list = list;
  }
}

/** Add a crew named `name` (trimmed) led by the person `leadId`; a blank name or one already used is refused (rejects). */
export async function addCrew(name: string, leadId: number): Promise<void> {
  const sheet = session.sheet;
  const k = await postJson<Crew>('/api/crews', { sheet, user: session.user, name, leadId });
  if (crews.sheet !== sheet || crews.list.some((x) => x.name === k.name)) return;
  crews.list.push(k);
  if (sheet) await loadPools(sheet);
}

/** Add a person to a crew; the crew's lead or a person already in it is refused (rejects). */
export async function addCrewMember(crew: string, personId: number): Promise<void> {
  const sheet = session.sheet;
  const k = await postJson<Crew>('/api/crew-members', { sheet, user: session.user, crew, personId });
  if (crews.sheet !== sheet) return;
  const i = crews.list.findIndex((x) => x.name === k.name);
  if (i >= 0) crews.list[i] = k;
  if (sheet) await loadPools(sheet);
}

/** A crew's due-total in cents: its lead's and members' due-totals added up, an n/a one skipped. */
export function crewDueCents(crew: Crew): number {
  let sum = 0;
  for (const id of [...(crew.leadId === null ? [] : [crew.leadId]), ...crew.members.map((m) => m.personId)]) {
    const p = people.list.find((x) => x.id === id);
    const d = p ? dueTotalOf(p) : null;
    if (d !== null) sum += d;
  }
  return sum;
}
