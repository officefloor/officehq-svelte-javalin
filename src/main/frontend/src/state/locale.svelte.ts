// The signed-in user's locale: how every figure on screen is shown to them. Entries are still typed
// with a dot, and exports and the audit are unchanged; only what the screen shows is formatted.
import { postJson } from '../api/http';

export type Locale = 'en' | 'de';
export const LOCALES: Locale[] = ['en', 'de'];

export const locale = $state<{ value: Locale }>({ value: 'en' });

const FIGURE = /^(-?)(\d+)\.(\d{2})$/;

/** A value as the screen shows it to the user: a figure (a number with two decimals) under de is
 *  1.234,56; anything else, or under en, is shown as it is. */
export function figure(value: string | number | null | undefined): string {
  const text = value === null || value === undefined ? '' : String(value);
  if (locale.value !== 'de') return text;
  const m = FIGURE.exec(text);
  if (!m) return text;
  return `${m[1]}${m[2].replace(/\B(?=(\d{3})+$)/g, '.')},${m[3]}`;
}

/** Take the user's locale as the server holds it (at sign-in). */
export function useLocale(value: string | undefined): void {
  locale.value = value === 'de' ? 'de' : 'en';
}

/** Save the signed-in user's locale. */
export async function saveLocale(value: Locale): Promise<void> {
  const res = await postJson<{ locale: string }>('/api/locale', { locale: value });
  useLocale(res.locale);
}
