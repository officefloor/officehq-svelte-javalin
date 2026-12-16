// The active sheet's settings: the clerk limit (two decimals; null is no limit) and the role of
// each user name (clerk, the default for any name, or steward).
import { getJson, postJson } from './api/http';

export type Role = { user: string; role: string };
export type Settings = { clerkLimit: string | null; roles: Role[] };

export const ROLES = ['clerk', 'steward'] as const;

export const settings = $state<Settings>({ clerkLimit: null, roles: [] });

const MONEY = /^(\d+(\.\d{1,2})?|\.\d{1,2})$/;

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}`;
}

function apply(s: Settings): void {
  settings.clerkLimit = s.clerkLimit;
  settings.roles = s.roles;
}

/** Re-read the sheet's settings from the store. */
export async function loadSettings(sheet: string): Promise<void> {
  apply(await getJson<Settings>(`${base(sheet)}/settings`));
}

/** Forget the settings shown (no sheet loaded). */
export function clearSettings(): void {
  apply({ clerkLimit: null, roles: [] });
}

/** Save the clerk limit; blank removes it. */
export async function saveClerkLimit(sheet: string, limit: string): Promise<void> {
  const v = limit.trim();
  if (v && !MONEY.test(v)) throw new Error('Enter the clerk limit as an amount of 0.00 or more, with up to two decimals.');
  apply(await postJson<Settings>(`${base(sheet)}/settings`, { clerkLimit: v }));
}

/** Assign a role to a user name. */
export async function setRole(sheet: string, user: string, role: string): Promise<void> {
  const u = user.trim();
  const r = role.trim();
  if (!u) throw new Error('Enter a user name.');
  if (!(ROLES as readonly string[]).includes(r)) throw new Error('Choose a role: clerk or steward.');
  apply(await postJson<Settings>(`${base(sheet)}/roles`, { user: u, role: r }));
}
