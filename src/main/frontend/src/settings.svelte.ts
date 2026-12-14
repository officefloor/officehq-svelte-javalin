// The active sheet's settings, by key; a value is null when blank. Re-read from the store whenever a
// sheet is loaded. clerk-limit: the highest due a clerk may settle, two decimals; blank is no limit.
// floor: the least a claim's live due can be, two decimals; it starts at 1.00 and cannot be blank.
// terms: the days after a claim's date it is due by, a whole number; it starts at 14 and cannot be blank.
// terms-A, terms-B, terms-C: a grade's own terms, a whole number, or blank for the sheet's terms. A claim's
// due-by is fixed by the server when the claim is created, from the terms of its person's grade then.
// late-pct: the percent of its figure an overdue claim gains for every full 30 days it is overdue, two
// decimals; it starts at 0.00 and cannot be blank.
// policy-date: yyyy-mm-dd, or blank for the sheet's today. A claim dated before it rounds half up, one
// dated on or after it half to even; a correction rounds by the date of the claim it corrects.
// period-numbering-from: yyyy-mm-dd, or blank for off. While it is a date and the sheet's today is on or
// after it, a claim opened is numbered within its period (<period name>-<n>, or X-<n> in no period).
// cap: the most a person's due-total can be, two decimals; blank means no cap.
import { getJson, putJson } from './api/http';
import { session } from './session.svelte';

export const SETTING_KEYS = ['clerk-limit', 'floor', 'terms', 'terms-A', 'terms-B', 'terms-C', 'late-pct', 'policy-date',
  'period-numbering-from', 'cap'] as const;
/** The per-grade terms keys. */
export const GRADE_TERMS_KEYS = ['terms-A', 'terms-B', 'terms-C'] as const;
function isGradeTerms(key: SettingKey): boolean {
  return (GRADE_TERMS_KEYS as readonly string[]).includes(key);
}
export type SettingKey = (typeof SETTING_KEYS)[number];

export const settings = $state<{ sheet: string | null; values: Partial<Record<SettingKey, string | null>> }>({
  sheet: null,
  values: {},
});

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/settings`;
}

/** The floor every sheet starts with. */
export const DEFAULT_FLOOR = '1.00';

/** The sheet's floor in cents. */
export function floorCents(): number {
  const [whole, frac = ''] = (settings.values.floor ?? DEFAULT_FLOOR).split('.');
  return Number(whole) * 100 + Number(frac.padEnd(2, '0'));
}

/** The sheet's cap in cents; null when there is none. */
export function capCents(): number | null {
  const v = settings.values.cap;
  if (v === null || v === undefined) return null;
  const [whole, frac = ''] = v.split('.');
  return Number(whole) * 100 + Number(frac.padEnd(2, '0'));
}

/** The terms every sheet starts with. */
export const DEFAULT_TERMS = '14';


/** The late percent every sheet starts with. */
export const DEFAULT_LATE_PCT = '0.00';

/** The sheet's late percent in hundredths of a percent. */
export function latePctHundredths(): number {
  const [whole, frac = ''] = (settings.values['late-pct'] ?? DEFAULT_LATE_PCT).split('.');
  return Number(whole) * 100 + Number(frac.padEnd(2, '0'));
}

/** The sheet's policy date (yyyy-mm-dd): the policy-date setting, or the sheet's today when blank. */
export function policyDate(): string | null {
  return settings.values['policy-date'] ?? session.today;
}

/** Whether a claim rounding by this date rounds half up (dated before the policy date); otherwise half to even. */
export function roundsHalfUp(roundDate: string): boolean {
  const policy = policyDate();
  return policy !== null && roundDate < policy;
}

/** A date as entered: yyyy-mm-dd and a real day. */
function validDate(t: string): boolean {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(t)) return false;
  const d = new Date(`${t}T00:00:00Z`);
  return !Number.isNaN(d.getTime()) && d.toISOString().slice(0, 10) === t;
}

/** A setting's value as entered: an amount 0.00 or more with up to two decimals; clerk-limit may also be blank. */
export function validSetting(key: SettingKey, text: string): boolean {
  const t = text.trim();
  if (t === '') return key === 'clerk-limit' || key === 'cap' || key === 'policy-date' || key === 'period-numbering-from' || isGradeTerms(key);
  if (key === 'policy-date' || key === 'period-numbering-from') return validDate(t);
  if (key === 'terms' || isGradeTerms(key)) return /^\d{1,5}$/.test(t);
  return /^\d{1,10}(\.\d{1,2})?$/.test(t);
}

export async function loadSettings(sheet: string): Promise<void> {
  settings.sheet = sheet;
  settings.values = {};
  const values = await getJson<Record<SettingKey, string | null>>(base(sheet));
  if (settings.sheet === sheet) settings.values = values;
}

/** Sets a setting (blank clears it). */
export async function saveSetting(sheet: string, key: SettingKey, value: string): Promise<void> {
  const s = await putJson<{ key: SettingKey; value: string | null }>(base(sheet), { key, value });
  if (settings.sheet === sheet) settings.values[s.key] = s.value;
}
