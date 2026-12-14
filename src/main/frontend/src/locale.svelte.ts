// The signed-in user's locale: how figures are shown on this user's screen. Saved per user on the
// server. Only display changes: entries are typed with a dot, and exports and audit lines keep
// the plain form.
import { putJson } from './api/http';

export type Locale = 'en' | 'de';

export const LOCALES: Locale[] = ['en', 'de'];

export const prefs = $state<{ locale: Locale }>({ locale: 'en' });

export function useLocale(locale: string | null | undefined): void {
  prefs.locale = locale === 'de' ? 'de' : 'en';
}

export async function saveLocale(locale: Locale): Promise<void> {
  const res = await putJson<{ locale: string }>('/api/user/locale', { locale });
  useLocale(res.locale);
}

const FIGURE = /^(-?)(\d+)\.(\d{2})$/;

/**
 * A text as the screen shows it to this user: a whole figure with two decimals ("1234.56") is
 * shown in the user's locale (de: "1.234,56"); every other text is shown as it is.
 */
export function fig(text: string | number | null | undefined): string {
  const s = text === null || text === undefined ? '' : String(text);
  if (prefs.locale !== 'de') return s;
  const m = FIGURE.exec(s);
  if (!m) return s;
  return `${m[1]}${m[2].replace(/\B(?=(\d{3})+(?!\d))/g, '.')},${m[3]}`;
}
