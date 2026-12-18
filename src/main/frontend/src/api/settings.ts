import { getJson, postJson } from './http';

/** A role a user name can have on a sheet; any name without one is a clerk. */
export type Role = 'clerk' | 'steward';

export const ROLES: Role[] = ['clerk', 'steward'];

export interface RoleRow {
  user: string;
  role: Role;
}

/** A sheet's settings: its clerk limit (two decimals; null for none) and the roles given to names. */
export interface Settings {
  clerkLimit: string | null;
  roles: RoleRow[];
}

/** An amount of 0.00 or more with up to two decimals. */
export const LIMIT = /^\d{1,10}(\.\d{1,2})?$/;

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}`;
}

export function getSettings(sheet: string): Promise<Settings> {
  return getJson<Settings>(`${base(sheet)}/settings`);
}

/** Save the clerk limit (blank: no limit); answers the settings as they now are. */
export function saveSettings(sheet: string, clerkLimit: string): Promise<Settings> {
  return postJson<Settings>(`${base(sheet)}/settings`, { clerkLimit });
}

/** Give a user name a role; answers the settings as they now are. */
export function setRole(sheet: string, user: string, role: string): Promise<Settings> {
  return postJson<Settings>(`${base(sheet)}/roles`, { user, role });
}
