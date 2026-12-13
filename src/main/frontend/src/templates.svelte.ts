// The claim templates of the active sheet, by name. Shared reactive state.
import { getJson, postJson } from './api/http';
import { session } from './session.svelte';
import { claims, type Claim } from './claims.svelte';

export type Template = { name: string; amount: string; note: string };

export const templates = $state({ sheet: '', list: [] as Template[] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}`;
}

/** Re-read the templates of `sheet` from the store. A reply for a sheet no longer active is dropped. */
export async function loadTemplates(sheet: string): Promise<void> {
  if (templates.sheet !== sheet) {
    templates.sheet = sheet;
    templates.list = [];
  }
  if (!sheet) return;
  const list = await getJson<Template[]>(`${base(sheet)}/templates`);
  if (session.sheet === sheet) templates.list = list;
}

/** Saves a template, replacing one of the same name; the store refuses a blank name or a bad amount. */
export async function saveTemplate(input: Template): Promise<void> {
  const sheet = session.sheet;
  const t = await postJson<Template>(`${base(sheet)}/templates`, input, session.user);
  if (session.sheet !== sheet) return;
  templates.list = [...templates.list.filter((x) => x.name !== t.name), t].sort((a, b) =>
    a.name < b.name ? -1 : a.name > b.name ? 1 : 0);
}

/** Adds a DRAFT claim to the person with the template's amount and note as the store holds them now. */
export async function claimFromTemplate(personId: number, name: string): Promise<Claim> {
  const sheet = session.sheet;
  const c = await postJson<Claim>(`${base(sheet)}/people/${personId}/claims/from-template`, { name }, session.user);
  if (session.sheet === sheet && !claims.list.some((x) => x.id === c.id)) claims.list.unshift(c);
  return c;
}
