// The active sheet's roles: a user name is a clerk (the default for any name), a steward or a viewer.
// Re-read from the store whenever a sheet is loaded. A clerk settles a claim only when its due is
// within the sheet's clerk limit (settings.svelte.ts); a steward settles anything; a viewer sees
// everything and changes nothing (the server refuses each change, and reports bulk items refused).
import { getJson, putJson } from './api/http';

export const ROLES = ['clerk', 'steward', 'viewer'] as const;
export type RoleName = (typeof ROLES)[number];
export type Role = { user: string; role: RoleName };

export const roles = $state<{ sheet: string | null; list: Role[] }>({ sheet: null, list: [] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/roles`;
}

export function validRole(text: string): text is RoleName {
  return (ROLES as readonly string[]).includes(text);
}

export async function loadRoles(sheet: string): Promise<void> {
  roles.sheet = sheet;
  roles.list = [];
  const list = await getJson<Role[]>(base(sheet));
  if (roles.sheet === sheet) roles.list = list;
}

/** Assigns a user name its role on the sheet. */
export async function setRole(sheet: string, user: string, role: RoleName): Promise<void> {
  const r = await putJson<Role>(base(sheet), { user, role });
  if (roles.sheet !== sheet) return;
  const i = roles.list.findIndex((x) => x.user === r.user);
  if (i >= 0) roles.list[i] = r;
  else roles.list = [...roles.list, r].sort((a, b) => a.user.localeCompare(b.user));
}
