// The settings of the active sheet: the role of each user name, the clerk limit, the floor, the cap, the terms, the late percent, the policy date and the period numbering from-date. Shared reactive state.
import { getJson, postJson } from './api/http';
import { session } from './session.svelte';
import type { Grade } from './people.svelte';

export type Role = 'clerk' | 'steward';
export const ROLES: Role[] = ['clerk', 'steward'];
export type RoleEntry = { user: string; role: Role };

export const DEFAULT_FLOOR = '1.00';
export const DEFAULT_TERMS = 14;
export const DEFAULT_LATE_PCT = '0.00';

/** The terms each grade has of its own, in days; null when it uses the sheet's terms. */
export type GradeTerms = Record<Grade, number | null>;
const NO_GRADE_TERMS: GradeTerms = { A: null, B: null, C: null };

type Saved = { clerkLimit: string | null; floor: string; cap: string | null; terms: number; gradeTerms: GradeTerms; latePct: string; policyDate: string; periodNumberingFrom: string };

/** `clerkLimit` is a two-decimal value, or null when there is no limit; `floor` is the two-decimal
 *  figure a claim's live due is at least (1.00 until it is set); `cap` is the two-decimal figure a person's
 *  due-total is at most, or null when there is none; `terms` is the number of days after
 *  its date a claim is due by (14 until it is set), for a grade without terms of its own in `gradeTerms`; a claim's due-by is fixed when it is created; `latePct` is the two-decimal percent of its figure an
 *  overdue claim gains for every full 30 days overdue (0.00 until it is set); `policyDate` is the
 *  yyyy-mm-dd date before which a claim's live figures round half up (half to even on or after it),
 *  or '' when blank: then it is the sheet's today; `periodNumberingFrom` is the yyyy-mm-dd date from
 *  which (while the sheet's today is on or after it) a claim opened is numbered within its period, or
 *  '' when off. */
export const settings = $state({ sheet: '', clerkLimit: null as string | null, floor: DEFAULT_FLOOR, cap: null as string | null, terms: DEFAULT_TERMS, gradeTerms: { ...NO_GRADE_TERMS } as GradeTerms, latePct: DEFAULT_LATE_PCT, policyDate: '', periodNumberingFrom: '', roles: [] as RoleEntry[] });

/** A clerk limit as entered: 0.00 or more, with up to two decimals. */
export const LIMIT = /^\d{1,12}(\.\d{1,2})?$/;

/** Terms as entered: a whole number of days, 0 or more. */
export const DAYS = /^\d{1,4}$/;

/** A date as entered: yyyy-mm-dd. */
export const DATE = /^\d{4}-\d{2}-\d{2}$/;

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}`;
}

/** Re-read the settings of `sheet` from the store. A reply for a sheet no longer active is dropped. */
export async function loadSettings(sheet: string): Promise<void> {
  if (settings.sheet !== sheet) {
    settings.sheet = sheet;
    settings.clerkLimit = null;
    settings.floor = DEFAULT_FLOOR;
    settings.cap = null;
    settings.terms = DEFAULT_TERMS;
    settings.gradeTerms = { ...NO_GRADE_TERMS };
    settings.latePct = DEFAULT_LATE_PCT;
    settings.policyDate = '';
    settings.periodNumberingFrom = '';
    settings.roles = [];
  }
  if (!sheet) return;
  const s = await getJson<Saved & { roles: RoleEntry[] }>(`${base(sheet)}/settings`);
  if (session.sheet === sheet) {
    settings.clerkLimit = s.clerkLimit;
    settings.floor = s.floor;
    settings.cap = s.cap;
    settings.terms = s.terms;
    settings.gradeTerms = s.gradeTerms;
    settings.latePct = s.latePct;
    settings.policyDate = s.policyDate;
    settings.periodNumberingFrom = s.periodNumberingFrom;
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

/** Saves the settings given: a blank clerk limit or cap means none, a blank floor, terms or late percent the
 *  default, blank terms of a grade the sheet's terms, a blank policy date the sheet's today, a blank period numbering from-date turns it off. */
export async function saveSettings(values: { clerkLimit?: string; floor?: string; cap?: string; terms?: string; 'terms-A'?: string; 'terms-B'?: string; 'terms-C'?: string; latePct?: string; policyDate?: string; periodNumberingFrom?: string }): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<Saved>(`${base(sheet)}/settings`, values, session.user);
  if (session.sheet === sheet) {
    settings.clerkLimit = r.clerkLimit;
    settings.floor = r.floor;
    settings.cap = r.cap;
    settings.terms = r.terms;
    settings.gradeTerms = r.gradeTerms;
    settings.latePct = r.latePct;
    settings.policyDate = r.policyDate;
    settings.periodNumberingFrom = r.periodNumberingFrom;
  }
}
