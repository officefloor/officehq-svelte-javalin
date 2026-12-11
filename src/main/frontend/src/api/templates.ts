import { getJson, postJson } from './http';
import type { Claim } from './claims';

/** A claim template on the sheet: a name, an amount and a note. */
export interface Template {
  name: string;
  amount: string;
  note: string;
}

function base(sheetId: string): string {
  return `/api/sheets/${encodeURIComponent(sheetId)}/templates`;
}

/** The sheet's claim templates, by name. */
export function listTemplates(sheetId: string): Promise<Template[]> {
  return getJson<Template[]>(base(sheetId));
}

/** Save a template, replacing the one of that name; answers the template saved. */
export function saveTemplate(sheetId: string, input: Template): Promise<Template> {
  return postJson<Template>(base(sheetId), input);
}

/** Add a draft claim for a person from the named template, as it is now; answers the claim added. */
export function addClaimFromTemplate(sheetId: string, personId: number, name: string): Promise<Claim> {
  return postJson<Claim>(`/api/sheets/${encodeURIComponent(sheetId)}/people/${personId}/claims/from-template`, { name });
}
