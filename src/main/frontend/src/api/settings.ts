import { getJson, postJson } from './http';
import type { Grade } from './people';

/** clerk is every name's role unless it was set to steward. */
export const ROLES = ['clerk', 'steward'] as const;
export type RoleName = (typeof ROLES)[number];

export interface Role {
  user: string;
  role: RoleName;
}

export interface Settings {
  /** The clerk limit with two decimals; null: no limit. */
  clerkLimit: string | null;
  /** The floor with two decimals: the least a claim's live due can be. */
  floor: string;
  /** The terms: the days after its date by which a claim is due. */
  terms: number;
  /** The late percent with two decimals: what an overdue claim's due gains of its figure per full 30 days overdue. */
  latePct: string;
  /** The policy date (YYYY-MM-DD); blank for the sheet's today. */
  policyDate: string;
  /** Period numbering from (YYYY-MM-DD); blank: off. */
  periodNumberingFrom: string;
  /** The terms of the grades that have their own, by grade; any other grade uses `terms`. */
  gradeTerms: Partial<Record<Grade, number>>;
  /** The cap with two decimals: the most a person's due-total can be; blank: none. */
  cap: string;
  /** The roles set on the sheet, by user name. */
  roles: Role[];
}

function base(sheetId: string): string {
  return `/api/sheets/${encodeURIComponent(sheetId)}`;
}

export function getSettings(sheetId: string): Promise<Settings> {
  return getJson<Settings>(`${base(sheetId)}/settings`);
}

/** Save the settings sent (an absent one is left as it is); a blank clerk limit means no limit. */
export function saveSettings(sheetId: string, input: { clerkLimit?: string; floor?: string; terms?: string; latePct?: string; policyDate?: string; periodNumberingFrom?: string; cap?: string; gradeTerms?: Partial<Record<Grade, string>> }): Promise<Settings> {
  return postJson<Settings>(`${base(sheetId)}/settings`, input);
}

/** Assign a role to a user name; refused unless the role is clerk or steward. */
export function setRole(sheetId: string, input: { user: string; role: string }): Promise<Role> {
  return postJson<Role>(`${base(sheetId)}/roles`, input);
}

export function isRole(text: string): text is RoleName {
  return (ROLES as readonly string[]).includes(text);
}

/** Terms: a whole number of days, 0 or more. */
export function isTerms(text: string): boolean {
  return /^\d{1,4}$/.test(text.trim());
}

/** A date: YYYY-MM-DD, or blank (a policy date's blank is the sheet's today; period numbering's is off). */
export function isPolicyDate(text: string): boolean {
  const t = text.trim();
  if (t === '') return true;
  if (!/^\d{4}-\d{2}-\d{2}$/.test(t)) return false;
  const d = new Date(`${t}T00:00:00Z`);
  return !Number.isNaN(d.getTime()) && d.toISOString().slice(0, 10) === t;
}

/** An amount of 0.00 or more with at most two decimals. */
export function isLimit(text: string): boolean {
  return /^\d{1,13}(\.\d{1,2})?$/.test(text.trim());
}
