// The settings of the active sheet: the role of each user name and the clerk limit. Shared reactive state.
import { getJson, postJson } from './api/http';
import { session } from './session.svelte';

export type Role = 'clerk' | 'steward';
export const ROLES: Role[] = ['clerk', 'steward'];
export type RoleEntry = { user: string; role: Role };

/** `clerkLimit` is a two-decimal value, or null when there is no limit. */
export const settings = $state({ sheet: '', clerkLimit: null as string | null, roles: [] as RoleEntry[] });

/** A clerk limit as entered: 0.00 or more, with up to two decimals. */
export const LIMIT = /^\d{1,12}(\.\d{1,2})?$/;

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}`;
}

/** Re-read the settings of `sheet` from the store. A reply for a sheet no longer active is dropped. */
export async function loadSettings(sheet: string): Promise<void> {
  if (settings.sheet !== sheet) {
    settings.sheet = sheet;
    settings.clerkLimit = null;
    settings.roles = [];
  }
  if (!sheet) return;
  const s = await getJson<{ clerkLimit: string | null; roles: RoleEntry[] }>(`${base(sheet)}/settings`);
  if (session.sheet === sheet) {
    settings.clerkLimit = s.clerkLimit;
    settings.roles = s.roles;
  }
}

export async function setRole(user: string, role: Role): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<RoleEntry>(`${base(sheet)}/roles`, { user, role }, session.user);
  if (session.sheet === sheet) {
    settings.roles = [...settings.roles.filter((x) => x.user !== r.user), r].sort((a, b) => a.user.localeCompare(b.user));
  }
}

/** Sets the clerk limit; blank means no limit. */
export async function saveClerkLimit(limit: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ clerkLimit: string | null }>(`${base(sheet)}/settings`, { clerkLimit: limit }, session.user);
  if (session.sheet === sheet) settings.clerkLimit = r.clerkLimit;
}
