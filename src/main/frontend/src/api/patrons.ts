import { getJson, postJson } from './http';

/** One person naming another on the same sheet as their patron. */
export interface Patron {
  personId: number;
  patronId: number;
}

/** Every patron named on the sheet, in the order named. */
export function listPatrons(sheetId: string): Promise<Patron[]> {
  return getJson<Patron[]>(`/api/sheets/${encodeURIComponent(sheetId)}/patrons`);
}

/** Name `patronId` as a patron of `personId`; refused for the person themselves or a patron twice. */
export function addPatron(sheetId: string, personId: number, patronId: number): Promise<Patron> {
  return postJson<Patron>(
    `/api/sheets/${encodeURIComponent(sheetId)}/people/${personId}/patrons`,
    { patronId },
  );
}
