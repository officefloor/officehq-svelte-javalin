// The active sheet's roles: a user name is a clerk (the default for any name), a steward, a viewer or
// restricted (a clerk who sees on the people list only their own person and their crews' people).
// Re-read from the store whenever a sheet is loaded. A clerk settles a claim only when its due is
// within the sheet's clerk limit (settings.svelte.ts); a steward settles anything; a viewer sees
// everything and changes nothing (the server refuses each change, and reports bulk items refused).
import { getJson, putJson } from './api/http';

export const ROLES = ['clerk', 'steward', 'viewer', 'restricted'] as const;
export type RoleName = (typeof ROLES)[number];
export type Role = { user: string; role: RoleName };

export const roles = $state<{ sheet: string | null; list: Role[]; mine: RoleName | null }>({
  sheet: null,
  list: [],
  mine: null,
});

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/roles`;
}

export function validRole(text: string): text is RoleName {
  return (ROLES as readonly string[]).includes(text);
}

export async function loadRoles(sheet: string): Promise<void> {
  roles.sheet = sheet;
  roles.list = [];
  roles.mine = null;
  const [list] = await Promise.all([getJson<Role[]>(base(sheet)), loadMyRole(sheet)]);
  if (roles.sheet === sheet) roles.list = list;
}

/** Re-reads the role the signed-in user acts in on the sheet (a delegation counts; as of the
 *  screen's as-of date when it has one). */
export async function loadMyRole(sheet: string): Promise<void> {
  const r = await getJson<Role>(`${base(sheet)}/mine`);
  if (roles.sheet === sheet) roles.mine = r.role;
}

/** Assigns a user name its role on the sheet. */
export async function setRole(sheet: string, user: string, role: RoleName): Promise<void> {
  const r = await putJson<Role>(base(sheet), { user, role });
  if (roles.sheet !== sheet) return;
  const i = roles.list.findIndex((x) => x.user === r.user);
  if (i >= 0) roles.list[i] = r;
  else roles.list = [...roles.list, r].sort((a, b) => a.user.localeCompare(b.user));
  await loadMyRole(sheet).catch(() => {});
}
