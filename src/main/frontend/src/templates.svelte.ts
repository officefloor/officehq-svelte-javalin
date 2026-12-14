// The active sheet's claim templates: a name, an amount and a note. A person's claim can be added
// from one (the server copies the template's amount and note as they are then). Re-read whenever a
// sheet is loaded.
import { getJson, postJson } from './api/http';
import { addLoadedClaim, type Claim } from './claims.svelte';

export type ClaimTemplate = { name: string; amount: string; note: string };

export const templates = $state<{ sheet: string | null; list: ClaimTemplate[] }>({ sheet: null, list: [] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/templates`;
}

export async function loadTemplates(sheet: string): Promise<void> {
  templates.sheet = sheet;
  templates.list = [];
  const list = await getJson<ClaimTemplate[]>(base(sheet));
  if (templates.sheet === sheet) templates.list = list;
}

/** Saves a template; saving a name again replaces that template. */
export async function saveTemplate(sheet: string, input: ClaimTemplate): Promise<void> {
  const t = await postJson<ClaimTemplate>(base(sheet), input);
  if (templates.sheet !== sheet) return;
  const i = templates.list.findIndex((x) => x.name === t.name);
  if (i >= 0) templates.list[i] = t;
  else templates.list.push(t);
}

/** Adds a DRAFT claim for the person from the named template, as the store holds it now. */
export async function addClaimFromTemplate(sheet: string, personId: number, template: string): Promise<void> {
  const c = await postJson<Claim>(
    `/api/sheets/${encodeURIComponent(sheet)}/people/${personId}/claims/template`,
    { template },
  );
  addLoadedClaim(sheet, c);
}
