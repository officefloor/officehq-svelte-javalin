// The signed-in user's locale: how the screen shows them figures. Kept per user on the server.
import { getJson, postJson } from './api/http';

export const LOCALES = ['en', 'de'] as const;
export type Locale = (typeof LOCALES)[number];

export const locale = $state<{ current: Locale }>({ current: 'en' });

/** Load the signed-in user's locale (en when they never chose one). */
export async function loadLocale(): Promise<void> {
  const res = await getJson<{ locale: Locale }>('/api/me/locale');
  locale.current = res.locale;
}

/** Save the signed-in user's locale. */
export async function saveLocale(value: string): Promise<void> {
  const res = await postJson<{ locale: Locale }>('/api/me/locale', { locale: value });
  locale.current = res.locale;
}

const FIGURE = /^(-?)(\d+)\.(\d{2})$/;

/** A value as the screen shows it: a figure with two decimals is shown in the user's locale
 *  (under de, 1.234,56); anything else as it is. */
export function fig(value: unknown): string {
  const text = value == null ? '' : String(value);
  if (locale.current !== 'de') return text;
  const m = FIGURE.exec(text);
  if (!m) return text;
  return `${m[1]}${m[2].replace(/\B(?=(\d{3})+(?!\d))/g, '.')},${m[3]}`;
}
