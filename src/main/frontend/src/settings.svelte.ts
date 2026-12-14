// The active sheet's settings, by key; a value is null when blank. Re-read from the store whenever a
// sheet is loaded. clerk-limit: the highest due a clerk may settle, two decimals; blank is no limit.
// floor: the least a claim's live due can be, two decimals; it starts at 1.00 and cannot be blank.
// terms: the days after a claim's date it is due by, a whole number; it starts at 14 and cannot be blank.
// late-pct: the percent of its figure an overdue claim gains for every full 30 days it is overdue, two
// decimals; it starts at 0.00 and cannot be blank.
import { getJson, putJson } from './api/http';

export const SETTING_KEYS = ['clerk-limit', 'floor', 'terms', 'late-pct'] as const;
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

/** The terms every sheet starts with. */
export const DEFAULT_TERMS = '14';

/** The sheet's terms in days. */
export function termsDays(): number {
  return Number(settings.values.terms ?? DEFAULT_TERMS);
}

/** The late percent every sheet starts with. */
export const DEFAULT_LATE_PCT = '0.00';

/** The sheet's late percent in hundredths of a percent. */
export function latePctHundredths(): number {
  const [whole, frac = ''] = (settings.values['late-pct'] ?? DEFAULT_LATE_PCT).split('.');
  return Number(whole) * 100 + Number(frac.padEnd(2, '0'));
}

/** A setting's value as entered: an amount 0.00 or more with up to two decimals; clerk-limit may also be blank. */
export function validSetting(key: SettingKey, text: string): boolean {
  const t = text.trim();
  if (t === '') return key === 'clerk-limit';
  if (key === 'terms') return /^\d{1,5}$/.test(t);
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
