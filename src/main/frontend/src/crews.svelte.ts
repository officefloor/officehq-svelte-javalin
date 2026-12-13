// The crews of the active sheet, in the order they were added. Shared reactive state.
import { getJson, postJson } from './api/http';
import { session } from './session.svelte';
import { people, liveClaims } from './people.svelte';
import { claimsOf } from './claims.svelte';
import { personDueCents, showHundredths } from './rates.svelte';
import { loadPools } from './pools.svelte';

export type CrewMember = { personId: number; name: string };

/** A crew: its name, its lead (a person of the sheet; none, with a blank `lead`, once the lead has
 *  left the sheet) and its members, other people of the sheet. */
export type Crew = { name: string; leadId: number | null; lead: string; members: CrewMember[] };

export const crews = $state({ sheet: '', list: [] as Crew[] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/crews`;
}

/** Re-read the crews of `sheet` from the store. A reply for a sheet no longer active is dropped. */
export async function loadCrews(sheet: string): Promise<void> {
  if (crews.sheet !== sheet) {
    crews.sheet = sheet;
    crews.list = [];
  }
  if (!sheet) return;
  const list = await getJson<Crew[]>(base(sheet));
  if (session.sheet === sheet) crews.list = list;
}

/** Adds a crew led by `leadId`; the store refuses a blank or repeated name, and a pool's name. */
export async function addCrew(name: string, leadId: number): Promise<void> {
  const sheet = session.sheet;
  const c = await postJson<Crew>(base(sheet), { name, leadId }, session.user);
  if (session.sheet === sheet && !crews.list.some((x) => x.name === c.name)) crews.list.push(c);
  // A crew is also a pool: its pool follows.
  await loadPools(sheet);
}

/** Adds a person to a crew; the store refuses the crew's lead and a person already in it. */
export async function addCrewMember(crew: string, personId: number): Promise<void> {
  const sheet = session.sheet;
  await postJson<void>(`${base(sheet)}/members`, { crew, personId }, session.user);
  await Promise.all([loadCrews(sheet), loadPools(sheet)]);
}

/** A crew's due-total: its lead's and its members' due-totals added up; a person whose due-total is
 *  n/a is skipped. */
export function crewDueTotal(crew: Crew): string {
  return showHundredths(crewDueCents(crew));
}

/** A crew's due-total (see crewDueTotal) in cents. */
export function crewDueCents(crew: Crew): bigint {
  let cents = 0n;
  for (const id of [...(crew.leadId === null ? [] : [crew.leadId]), ...crew.members.map((m) => m.personId)]) {
    const p = people.list.find((x) => x.id === id);
    if (!p) continue;
    cents += personDueCents(liveClaims(p, claimsOf(p.id)), p) ?? 0n;
  }
  return cents;
}
