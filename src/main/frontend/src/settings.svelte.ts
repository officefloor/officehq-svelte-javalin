// The active sheet's settings, by key; a value is null when blank. Re-read from the store whenever a
// sheet is loaded. clerk-limit: the highest due a clerk may settle, two decimals; blank is no limit.
import { getJson, putJson } from './api/http';

export const SETTING_KEYS = ['clerk-limit'] as const;
export type SettingKey = (typeof SETTING_KEYS)[number];

export const settings = $state<{ sheet: string | null; values: Partial<Record<SettingKey, string | null>> }>({
  sheet: null,
  values: {},
});

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/settings`;
}

/** A setting's value as entered: blank, or for clerk-limit an amount 0.00 or more with up to two decimals. */
export function validSetting(key: SettingKey, text: string): boolean {
  const t = text.trim();
  if (t === '') return true;
  switch (key) {
    case 'clerk-limit':
      return /^\d{1,10}(\.\d{1,2})?$/.test(t);
  }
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
