// The signed-in user's locale: how the figures on the screen are shown to them. Shared reactive state.
// Entries are typed with a dot whatever the locale; exports and audit lines are not affected.
import { postJson } from './api/http';
import { session } from './session.svelte';

export const LOCALES = ['en', 'de'] as const;
export type Locale = (typeof LOCALES)[number];
export const DEFAULT_LOCALE: Locale = 'en';

export const locale = $state({ current: DEFAULT_LOCALE as Locale });

/** Saves the signed-in user's locale; the screen shows figures in it from then on. */
export async function saveLocale(value: Locale): Promise<void> {
  const res = await postJson<{ user: string; locale: Locale }>('/api/locale', { locale: value }, session.user);
  if (res.user === session.user) locale.current = res.locale;
}

const FIGURE = /^(-?)(\d+)\.(\d{2})$/;

/** A value as the user's locale shows it: a figure (a number with two decimals) under de is shown as
 *  1.234,56; anything else, and everything under en, is shown as it is. */
export function fig<T>(value: T): T | string {
  if (locale.current !== 'de' || typeof value !== 'string') return value;
  const m = FIGURE.exec(value);
  if (!m) return value;
  return `${m[1]}${m[2].replace(/\B(?=(\d{3})+$)/g, '.')},${m[3]}`;
}
