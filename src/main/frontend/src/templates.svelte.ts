// The active sheet's claim templates (name, amount, note), in the order they were first saved. A person's
// claim can be made from one: the store copies the template's amount and note as they are then.
import { getJson, postJson } from './api/http';
import { session } from './session.svelte';
import { claims, type Claim } from './claims.svelte';

export type Template = { name: string; amount: string; note: string };

export const templates = $state<{ sheet: string | null; list: Template[] }>({
  sheet: null,
  list: [],
});

/** Re-read the templates of `sheet` from the store; a reply for a sheet no longer active is dropped. */
export async function loadTemplates(sheet: string): Promise<void> {
  if (templates.sheet !== sheet) {
    templates.sheet = sheet;
    templates.list = [];
  }
  const list = await getJson<Template[]>(`/api/sheets/${encodeURIComponent(sheet)}/templates`);
  if (session.sheet === sheet) {
    templates.sheet = sheet;
    templates.list = list;
  }
}

/** Save a template: one of the same name is replaced. A blank name or a refused amount is refused (rejects). */
export async function saveTemplate(f: Template): Promise<void> {
  const sheet = session.sheet;
  const t = await postJson<Template>('/api/templates', { sheet, user: session.user, ...f });
  if (templates.sheet !== sheet) return;
  const i = templates.list.findIndex((x) => x.name === t.name);
  if (i >= 0) templates.list[i] = t;
  else templates.list.push(t);
}

/** Add a DRAFT claim for the person from the template `name` as the store holds it now; refused (rejects) by any rule of the claim form. */
export async function claimFromTemplate(personId: number, name: string): Promise<void> {
  const sheet = session.sheet;
  const c = await postJson<Claim>(`/api/people/${personId}/claims/from-template`, { sheet, user: session.user, template: name });
  if (claims.sheet === sheet) claims.list.unshift(c);
}
