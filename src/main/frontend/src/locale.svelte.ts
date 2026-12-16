// The signed-in user's locale: how the figures on their screen are shown. Entries are always typed
// with a dot, and exports and audit lines never change; only what the screen shows does.
//
//   import { locale, fig } from './locale.svelte';
//   locale.current   // 'en' until the user chooses another; saved per user on the server
//   fig('1234.56')   // '1234.56' under en, '1.234,56' under de; any other text as it is

import { getJson, postJson } from './api/http';

export const LOCALES = ['en', 'de'] as const;
export type Locale = (typeof LOCALES)[number];

export const locale = $state<{ current: Locale }>({ current: 'en' });

const FIGURE = /^(-?)(\d+)\.(\d{2})$/;

/** A cell's text as this user's locale shows it: a whole two-decimal number is localised. */
export function fig(value: unknown): string {
  if (value === null || value === undefined) return '';
  const text = String(value);
  if (locale.current !== 'de') return text;
  const m = FIGURE.exec(text);
  if (!m) return text;
  const [, sign, whole, frac] = m;
  return `${sign}${whole.replace(/\B(?=(\d{3})+(?!\d))/g, '.')},${frac}`;
}

/** Re-reads the signed-in user's saved locale. */
export async function loadLocale(): Promise<void> {
  const res = await getJson<{ locale: Locale }>('/api/user/locale');
  locale.current = res.locale;
}

/** Saves the signed-in user's locale. */
export async function saveLocale(next: Locale): Promise<void> {
  const res = await postJson<{ locale: Locale }>('/api/user/locale', { locale: next });
  locale.current = res.locale;
}
