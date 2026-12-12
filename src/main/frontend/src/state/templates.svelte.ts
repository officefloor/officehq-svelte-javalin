// The active sheet's claim templates (name, amount, note), in the order first saved. A claim made
// from one copies its amount and note as they are then. Loaded with the sheet's people
// (people.svelte.ts).
import { getJson, postJson } from '../api/http';
import { claims, type Claim } from './claims.svelte';

export interface ClaimTemplate {
  name: string;
  amount: string; // two decimals
  note: string;
}

export const templates = $state({ sheet: '', list: [] as ClaimTemplate[] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/templates`;
}

export function fetchTemplates(sheet: string): Promise<ClaimTemplate[]> {
  return getJson<ClaimTemplate[]>(base(sheet));
}

/** Save a template, replacing one of the same name; rejects when refused. */
export async function saveTemplate(name: string, amount: string, note: string): Promise<void> {
  const sheet = templates.sheet;
  const saved = await postJson<ClaimTemplate>(base(sheet), { name, amount, note });
  if (templates.sheet !== sheet) return;
  const i = templates.list.findIndex((t) => t.name === saved.name);
  if (i >= 0) templates.list[i] = saved;
  else templates.list.push(saved);
}

/** Add a DRAFT claim for the person from the named template; rejects when refused. */
export async function claimFromTemplate(personId: number, name: string): Promise<void> {
  const sheet = claims.sheet;
  const added = await postJson<Claim>(
    `/api/sheets/${encodeURIComponent(sheet)}/people/${personId}/claims-from-template`,
    { name },
  );
  if (claims.sheet !== sheet) return;
  claims.list.unshift(added);
}
