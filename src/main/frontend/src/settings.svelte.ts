// The active sheet's settings: the role each user name holds (a name with none is a clerk) and the
// clerk limit, the largest due a clerk may settle (two decimals as text; null means no limit), and the
// floor, the least a claim's live due can be (two decimals as text; it starts at 1.00), and the terms,
// the number of days after its date a claim is due by (whole days as text; they start at 14), and the
// late percent, what an overdue claim gains of its figure for every full 30 days overdue (two decimals
// as text; it starts at 0.00), and the policy date (YYYY-MM-DD; blank means the sheet's today): a claim
// dated before it rounds its live figures half up, one dated on or after it half to even, and the period
// numbering from (YYYY-MM-DD; blank means off): from it on, a claim opened is numbered within its period.
import { getJson, postJson } from './api/http';
import { session } from './session.svelte';
import type { Grade } from './people.svelte';

export type Role = 'clerk' | 'steward';
export const ROLES: Role[] = ['clerk', 'steward'];

export type RoleRow = { user: string; role: Role };

/** The floor a sheet starts with. */
export const DEFAULT_FLOOR = '1.00';

/** The terms a sheet starts with, in days. */
export const DEFAULT_TERMS = '14';

/** The late percent a sheet starts with. */
export const DEFAULT_LATE_PCT = '0.00';

/** Terms the form accepts: a whole number of days, 0 or more. */
export const DAYS = /^\d{1,4}$/;

export const settings = $state<{ sheet: string | null; clerkLimit: string | null; floor: string;
  /** The cap, the most a person's due-total can be (two decimals as text; null means none). */
  cap: string | null; terms: string; latePct: string; policyDate: string; periodNumberingFrom: string; roles: RoleRow[];
  /** Each grade's own terms in days; a grade absent uses the sheet's terms. */
  gradeTerms: Partial<Record<Grade, string>> }>({
  sheet: null,
  clerkLimit: null,
  floor: DEFAULT_FLOOR,
  cap: null,
  terms: DEFAULT_TERMS,
  latePct: DEFAULT_LATE_PCT,
  policyDate: '',
  periodNumberingFrom: '',
  roles: [],
  gradeTerms: {},
});

/** A clerk limit the form accepts: 0.00 or more, up to two decimals (or blank, for no limit). */
export const LIMIT = /^\d{1,10}(\.\d{1,2})?$/;

/** Re-read the settings of `sheet` from the store; a reply for a sheet no longer active is dropped. */
export async function loadSettings(sheet: string): Promise<void> {
  if (settings.sheet !== sheet) {
    settings.sheet = sheet;
    settings.clerkLimit = null;
    settings.floor = DEFAULT_FLOOR;
    settings.cap = null;
    settings.terms = DEFAULT_TERMS;
    settings.latePct = DEFAULT_LATE_PCT;
    settings.policyDate = '';
    settings.periodNumberingFrom = '';
    settings.roles = [];
    settings.gradeTerms = {};
  }
  const s = await getJson<{ clerkLimit: string | null; floor: string; cap: string | null; terms: string; latePct: string; policyDate: string; periodNumberingFrom: string; roles: RoleRow[]; gradeTerms: Partial<Record<Grade, string>> }>(
    `/api/sheets/${encodeURIComponent(sheet)}/settings`,
  );
  if (session.sheet === sheet) {
    settings.sheet = sheet;
    settings.clerkLimit = s.clerkLimit;
    settings.floor = s.floor;
    settings.cap = s.cap ?? null;
    settings.terms = s.terms;
    settings.latePct = s.latePct;
    settings.policyDate = s.policyDate ?? '';
    settings.periodNumberingFrom = s.periodNumberingFrom ?? '';
    settings.roles = s.roles;
    settings.gradeTerms = s.gradeTerms ?? {};
  }
}

/** Assign `role` to the user `name` on the active sheet. */
export async function setRole(name: string, role: Role): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<RoleRow>('/api/roles', { sheet, user: session.user, name, role });
  if (settings.sheet !== sheet) return;
  settings.roles = [...settings.roles.filter((x) => x.user !== r.user), r].sort((a, b) => a.user.localeCompare(b.user));
}

/** Set the clerk limit (blank: no limit). */
export async function setClerkLimit(value: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ value: string | null }>('/api/settings', {
    sheet,
    user: session.user,
    key: 'clerk-limit',
    value,
  });
  if (settings.sheet === sheet) settings.clerkLimit = r.value;
}

/** Set the floor, the least a claim's live due can be. */
export async function setFloor(value: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ value: string }>('/api/settings', { sheet, user: session.user, key: 'floor', value });
  if (settings.sheet === sheet) settings.floor = r.value;
}

/** Set the cap, the most a person's due-total can be (blank: none). */
export async function setCap(value: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ value: string | null }>('/api/settings', { sheet, user: session.user, key: 'cap', value });
  if (settings.sheet === sheet) settings.cap = r.value;
}

/** Set the terms, the number of days after its date a claim is due by. */
export async function setTerms(value: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ value: string }>('/api/settings', { sheet, user: session.user, key: 'terms', value });
  if (settings.sheet === sheet) settings.terms = r.value;
}

/** Set a grade's own terms in days (blank: the grade uses the sheet's terms). */
export async function setGradeTerms(grade: Grade, value: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ value: string | null }>('/api/settings', { sheet, user: session.user, key: `terms-${grade}`, value });
  if (settings.sheet !== sheet) return;
  const next = { ...settings.gradeTerms };
  if (r.value === null || r.value === '') delete next[grade];
  else next[grade] = r.value;
  settings.gradeTerms = next;
}

/** Set the late percent, what an overdue claim gains of its figure for every full 30 days overdue. */
export async function setLatePct(value: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ value: string }>('/api/settings', { sheet, user: session.user, key: 'late-pct', value });
  if (settings.sheet === sheet) settings.latePct = r.value;
}

/** A policy date the form accepts (or blank, for the sheet's today). */
export const POLICY_DATE = /^\d{4}-\d{2}-\d{2}$/;

/** Set the policy date (blank: the sheet's today), which decides how claims' live figures round. */
export async function setPolicyDate(value: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ value: string | null }>('/api/settings', { sheet, user: session.user, key: 'policy-date', value });
  if (settings.sheet === sheet) settings.policyDate = r.value ?? '';
}

/** Set the period numbering from (blank: off); from it on, claims opened are numbered within their period. */
export async function setPeriodNumberingFrom(value: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ value: string | null }>('/api/settings', { sheet, user: session.user, key: 'period-numbering-from', value });
  if (settings.sheet === sheet) settings.periodNumberingFrom = r.value ?? '';
}
