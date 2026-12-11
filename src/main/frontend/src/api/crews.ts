import { getJson, postJson } from './http';

/** A member of a crew: the person and their name. */
export interface CrewMember {
  personId: number;
  name: string;
}

/** A crew on the sheet: its name, its lead (id and name) and its members in the order they were added. */
export interface Crew {
  id: number;
  name: string;
  /** Null when the lead has left the sheet (its name then blank). */
  leadId: number | null;
  lead: string;
  members: CrewMember[];
}

function base(sheetId: string): string {
  return `/api/sheets/${encodeURIComponent(sheetId)}/crews`;
}

/** The sheet's crews, in the order they were added. */
export function listCrews(sheetId: string): Promise<Crew[]> {
  return getJson<Crew[]>(base(sheetId));
}

/** Add a crew with its lead; refused when the name is blank or already used. Answers the crew added. */
export function addCrew(sheetId: string, name: string, leadId: number): Promise<Crew> {
  return postJson<Crew>(base(sheetId), { name, leadId });
}

/** Add a person to a crew; refused for its lead or a person already in it. Answers the crew. */
export function addCrewMember(sheetId: string, crewId: number, personId: number): Promise<Crew> {
  return postJson<Crew>(`${base(sheetId)}/${crewId}/members`, { personId });
}
