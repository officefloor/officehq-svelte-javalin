// The active sheet's settings: the clerk limit (two decimals; null is no limit), the floor (two
// decimals, 1.00 unless set: a claim's live due is at least it), the terms (whole days, 14 unless
// set: a claim is due by its date plus them), the late percent (two decimals, 0.00 unless set:
// an overdue claim's due gains it for every full 30 days overdue) and the role of each user name
// (clerk, the default for any name, or steward). The policy date (blank: the sheet's today)
// decides how a claim's live figures round: before it half up, on or after it half to even.
import { getJson, postJson } from './api/http';
import type { Grade } from './people.svelte';

export type Role = { user: string; role: string };
export type Settings = { clerkLimit: string | null; floor: string; terms: number; latePct: string; roles: Role[];
  /** The policy date set (YYYY-MM-DD); '' when blank, and the sheet's today is the policy date. */
  policyDate: string;
  /** Period numbering from (YYYY-MM-DD); '' when blank (off). */
  periodNumberingFrom: string;
  /** The grades' own terms (whole days), by grade; a grade not listed uses the sheet's terms. */
  gradeTerms: Partial<Record<Grade, number>>;
  /** The cap (two decimals): a person's due-total is at most it; '' when blank (none). */
  cap: string };

export const ROLES = ['clerk', 'steward'] as const;

export const DEFAULT_FLOOR = '1.00';

export const DEFAULT_TERMS = 14;

export const DEFAULT_LATE_PCT = '0.00';

export const settings = $state<Settings>({ clerkLimit: null, floor: DEFAULT_FLOOR, terms: DEFAULT_TERMS, latePct: DEFAULT_LATE_PCT, roles: [], policyDate: '', periodNumberingFrom: '', gradeTerms: {}, cap: '' });

const MONEY = /^(\d+(\.\d{1,2})?|\.\d{1,2})$/;
const DAYS = /^\d{1,5}$/;
const DATE = /^\d{4}-\d{2}-\d{2}$/;

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}`;
}

function apply(s: Settings): void {
  settings.clerkLimit = s.clerkLimit;
  settings.floor = s.floor;
  settings.terms = s.terms;
  settings.latePct = s.latePct;
  settings.roles = s.roles;
  settings.policyDate = s.policyDate ?? '';
  settings.periodNumberingFrom = s.periodNumberingFrom ?? '';
  settings.gradeTerms = s.gradeTerms ?? {};
  settings.cap = s.cap ?? '';
}

/** The terms in force for a grade: its own, else the sheet's. */
export function termsFor(grade: Grade): number {
  return settings.gradeTerms[grade] ?? settings.terms;
}

/** Re-read the sheet's settings from the store. */
export async function loadSettings(sheet: string): Promise<void> {
  apply(await getJson<Settings>(`${base(sheet)}/settings`));
}

/** Forget the settings shown (no sheet loaded). */
export function clearSettings(): void {
  apply({ clerkLimit: null, floor: DEFAULT_FLOOR, terms: DEFAULT_TERMS, latePct: DEFAULT_LATE_PCT, roles: [], policyDate: '', periodNumberingFrom: '', gradeTerms: {}, cap: '' });
}

/** Save the settings given (a key left undefined is left as it is): a blank clerk limit removes
 *  it; the floor must be an amount; the terms a whole number of days. */
export async function saveSettings(sheet: string, changed: { clerkLimit?: string; floor?: string; terms?: string; latePct?: string; policyDate?: string; periodNumberingFrom?: string; gradeTerms?: Partial<Record<Grade, string>>; cap?: string }): Promise<void> {
  const body: { clerkLimit?: string; floor?: string; terms?: string; latePct?: string; policyDate?: string; periodNumberingFrom?: string; gradeTerms?: Partial<Record<Grade, string>>; cap?: string } = {};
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
  if (changed.terms !== undefined) {
    const v = changed.terms.trim();
    if (!DAYS.test(v)) throw new Error('Enter the terms as a whole number of days, 0 or more.');
    body.terms = v;
  }
  if (changed.gradeTerms !== undefined) {
    const out: Partial<Record<Grade, string>> = {};
    for (const [grade, raw] of Object.entries(changed.gradeTerms) as [Grade, string | undefined][]) {
      if (raw === undefined) continue;
      const v = raw.trim();
      if (v && !DAYS.test(v)) throw new Error(`Enter the terms for grade ${grade} as a whole number of days, 0 or more (blank: the sheet's terms).`);
      out[grade] = v;
    }
    if (Object.keys(out).length > 0) body.gradeTerms = out;
  }
  if (changed.latePct !== undefined) {
    const v = changed.latePct.trim();
    if (!MONEY.test(v)) throw new Error('Enter the late percent as a percent of 0.00 or more, with up to two decimals.');
    body.latePct = v;
  }
  if (changed.policyDate !== undefined) {
    const v = changed.policyDate.trim();
    if (v && !DATE.test(v)) throw new Error("Enter the policy date as YYYY-MM-DD, or leave it blank for the sheet's today.");
    body.policyDate = v;
  }
  if (changed.periodNumberingFrom !== undefined) {
    const v = changed.periodNumberingFrom.trim();
    if (v && !DATE.test(v)) throw new Error('Enter the period numbering from date as YYYY-MM-DD, or leave it blank for off.');
    body.periodNumberingFrom = v;
  }
  if (changed.cap !== undefined) {
    const v = changed.cap.trim();
    if (v && !MONEY.test(v)) throw new Error('Enter the cap as an amount of 0.00 or more, with up to two decimals, or leave it blank for none.');
    body.cap = v;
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
