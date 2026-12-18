import { getJson, postJson } from './http';
import type { Claim } from './claims';

/** A claim template: a name, an amount (two decimals) and a note. */
export interface Template {
  name: string;
  amount: string;
  note: string;
}

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/templates`;
}

/** The sheet's templates, in the order first saved. */
export function getTemplates(sheet: string): Promise<Template[]> {
  return getJson<Template[]>(base(sheet));
}

/** Save a template (saving a name again replaces it); answers the list as it now is. A blank name,
 *  or an amount the claim form would refuse, is refused (400). */
export function saveTemplate(sheet: string, t: Template): Promise<Template[]> {
  return postJson<Template[]>(base(sheet), t);
}

/** Add a DRAFT claim to the person with the template's amount and note as they are now, dated as
 *  a claim with no date; refused as the claim form is, and (404) when there is no such template. */
export function claimFromTemplate(sheet: string, personId: number, template: string): Promise<Claim> {
  return postJson<Claim>(`/api/sheets/${encodeURIComponent(sheet)}/people/${personId}/claims/from-template`, { template });
}
