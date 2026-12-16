// The active sheet's settings: the clerk limit (two decimals; null is no limit), the floor (two
// decimals, 1.00 unless set: a claim's live due is at least it) and the role of each user name
// (clerk, the default for any name, or steward).
import { getJson, postJson } from './api/http';

export type Role = { user: string; role: string };
export type Settings = { clerkLimit: string | null; floor: string; roles: Role[] };

export const ROLES = ['clerk', 'steward'] as const;

export const DEFAULT_FLOOR = '1.00';

export const settings = $state<Settings>({ clerkLimit: null, floor: DEFAULT_FLOOR, roles: [] });

const MONEY = /^(\d+(\.\d{1,2})?|\.\d{1,2})$/;

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}`;
}

function apply(s: Settings): void {
  settings.clerkLimit = s.clerkLimit;
  settings.floor = s.floor;
  settings.roles = s.roles;
}

/** Re-read the sheet's settings from the store. */
export async function loadSettings(sheet: string): Promise<void> {
  apply(await getJson<Settings>(`${base(sheet)}/settings`));
}

/** Forget the settings shown (no sheet loaded). */
export function clearSettings(): void {
  apply({ clerkLimit: null, floor: DEFAULT_FLOOR, roles: [] });
}

/** Save the settings given (a key left undefined is left as it is): a blank clerk limit removes
 *  it; the floor must be an amount. */
export async function saveSettings(sheet: string, changed: { clerkLimit?: string; floor?: string }): Promise<void> {
  const body: { clerkLimit?: string; floor?: string } = {};
  if (changed.clerkLimit !== undefined) {
    const v = changed.clerkLimit.trim();
    if (v && !MONEY.test(v)) throw new Error('Enter the clerk limit as an amount of 0.00 or more, with up to two decimals.');
    body.clerkLimit = v;
  }
  if (changed.floor !== undefined) {
    const v = changed.floor.trim();
    if (!MONEY.test(v)) throw new Error('Enter the floor as an amount of 0.00 or more, with up to two decimals.');
    body.floor = v;
  }
  apply(await postJson<Settings>(`${base(sheet)}/settings`, body));
}

/** Assign a role to a user name. */
export async function setRole(sheet: string, user: string, role: string): Promise<void> {
  const u = user.trim();
  const r = role.trim();
  if (!u) throw new Error('Enter a user name.');
  if (!(ROLES as readonly string[]).includes(r)) throw new Error('Choose a role: clerk or steward.');
  apply(await postJson<Settings>(`${base(sheet)}/roles`, { user: u, role: r }));
}
