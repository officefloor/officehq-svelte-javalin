import { getJson, postJson } from './http';

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/crews`;
}

/** A crew member: a person of the sheet. */
export interface CrewMember {
  personId: number;
  name: string;
}

export interface Crew {
  id: number;
  name: string;
  /** The lead: a person of the sheet, never also a member; null once the lead has left the sheet. */
  leadId: number | null;
  lead: string | null;
  /** In the order they were added. */
  members: CrewMember[];
}

/** The sheet's crews, in the order they were added. */
export function getCrews(sheet: string): Promise<Crew[]> {
  return getJson<Crew[]>(base(sheet));
}

/** Add a crew (name trimmed) with a lead; answers the crews as they now are. A blank or used name is refused. */
export function addCrew(sheet: string, name: string, leadId: number): Promise<Crew[]> {
  return postJson<Crew[]>(base(sheet), { name, leadId });
}

/** Add a person to a crew; answers the crews as they now are. The lead, or a person already in the crew, is refused. */
export function addCrewMember(sheet: string, crewId: number, personId: number): Promise<Crew[]> {
  return postJson<Crew[]>(`${base(sheet)}/${crewId}/members`, { personId });
}

/** A crew's due-total in cents: the lead's and the members' due-totals added up, n/a skipped. */
export function crewDueCents(crew: Crew, due: (personId: number) => number | null): number {
  return [...(crew.leadId === null ? [] : [crew.leadId]), ...crew.members.map((m) => m.personId)].reduce((sum, id) => sum + (due(id) ?? 0), 0);
}
