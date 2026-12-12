// The active sheet's settings (the clerk limit, the floor, the terms and each grade's own terms, the late percent, the policy date, the period numbering date and the cap) and the roles it assigns to user names.
// Loaded with the sheet's people (people.svelte.ts).
import { getJson, postJson } from '../api/http';
import { session } from './session.svelte';

export type RoleName = 'clerk' | 'steward';

export interface Role {
  user: string;
  role: RoleName;
}

export const ROLES: RoleName[] = ['clerk', 'steward'];

/** `values` holds each setting by key; '' when it is blank. */
export const settings = $state({ sheet: '', values: {} as Record<string, string>, roles: [] as Role[] });

/** A clerk limit the server accepts: 0 or more, up to two decimals; blank for no limit. */
export const LIMIT = /^(\d{1,10}(\.\d{1,2})?|\.\d{1,2})?$/;

/** A cap the server accepts: 0 or more, up to two decimals; blank for no cap. */
export const CAP = /^(\d{1,10}(\.\d{1,2})?|\.\d{1,2})?$/;

/** A floor the server accepts: 0 or more, up to two decimals. */
export const FLOOR = /^(\d{1,10}(\.\d{1,2})?|\.\d{1,2})$/;

/** Terms the server accepts: a whole number of days, 0 or more. */
export const TERMS = /^\d{1,4}$/;

/** A grade's own terms the server accepts: a whole number of days, 0 or more, or blank for the
 *  sheet's terms. */
export const GRADE_TERMS = /^(\d{1,4})?$/;

/** A late percent the server accepts: 0 or more, up to two decimals. */
export const LATE_PCT = /^(\d{1,7}(\.\d{1,2})?|\.\d{1,2})$/;

/** The percent of an overdue claim's figure added per full 30 days overdue: 0.00 unless changed. */
export function latePct(): string {
  return settings.values['late-pct'] || '0.00';
}

/** A policy date the server accepts: yyyy-mm-dd, or blank for the sheet's today. */
export const POLICY_DATE = /^(\d{4}-\d{2}-\d{2})?$/;

/** The date that splits rounding: a claim dated before it rounds half up, on or after it half to
 *  even. The sheet's today when blank. */
export function policyDate(): string {
  return settings.values['policy-date'] || session.today;
}

/** A period numbering date the server accepts: yyyy-mm-dd, or blank for off. */
export const PERIOD_NUMBERING_FROM = /^(\d{4}-\d{2}-\d{2})?$/;

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}`;
}

export function fetchSettings(sheet: string): Promise<Record<string, string>> {
  return getJson<Record<string, string>>(`${base(sheet)}/settings`);
}

export function fetchRoles(sheet: string): Promise<Role[]> {
  return getJson<Role[]>(`${base(sheet)}/roles`);
}

export async function saveSetting(key: string, value: string): Promise<void> {
  const sheet = settings.sheet;
  const saved = await postJson<{ key: string; value: string }>(`${base(sheet)}/settings`, { key, value });
  if (settings.sheet === sheet) settings.values[saved.key] = saved.value;
}

export async function setRole(user: string, role: string): Promise<void> {
  const sheet = settings.sheet;
  const saved = await postJson<Role>(`${base(sheet)}/roles`, { user, role });
  if (settings.sheet !== sheet) return;
  const i = settings.roles.findIndex((r) => r.user === saved.user);
  if (i >= 0) settings.roles[i] = saved;
  else settings.roles.push(saved);
}
