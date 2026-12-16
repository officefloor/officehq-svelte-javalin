// The active sheet's claim templates: a name, an amount and a note. A person's row adds a DRAFT
// claim from one, with the template's amount and note as they are at that moment.
import { getJson, postJson } from './api/http';
import { people, type Claim } from './people.svelte';
import { noteTags } from './tags.svelte';

export type Template = { name: string; amount: string; note: string };

export const templates = $state<{ list: Template[] }>({ list: [] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}`;
}

export async function loadTemplates(sheet: string): Promise<void> {
  templates.list = await getJson<Template[]>(`${base(sheet)}/templates`);
}

export function clearTemplates(): void {
  templates.list = [];
}

/** Save a template (its name trimmed); saving a name again replaces it. The server refuses a blank
 *  name and an amount the claim form would refuse. */
export async function saveTemplate(sheet: string, name: string, amount: string, note: string): Promise<void> {
  const n = name.trim();
  if (!n) throw new Error("Enter the template's name.");
  templates.list = await postJson<Template[]>(`${base(sheet)}/templates`, { name: n, amount: amount.trim(), note: note.trim() });
}

/** Add a DRAFT claim to the person from the named template, by every rule of the claim form. */
export async function addClaimFromTemplate(sheet: string, personId: number, name: string): Promise<void> {
  if (!name) throw new Error('Choose a template.');
  const created = await postJson<Claim>(`${base(sheet)}/people/${personId}/claims/template`, { name });
  noteTags(created);
  const p = people.list.find((x) => x.id === personId);
  if (p) p.claims.unshift(created);
}
