// The signed-in user's locale: how the screen shows them figures. Kept per user by the store.
// Only what is shown changes: entries are still typed with a dot, and exports and audit lines keep it.
import { postJson } from './api/http';

export const LOCALES = ['en', 'de'] as const;
export type Locale = (typeof LOCALES)[number];

export const locale = $state<{ current: Locale }>({ current: 'en' });

/** Save `next` as `user`'s locale. */
export async function saveLocale(user: string, next: Locale): Promise<void> {
  const res = await postJson<{ user: string; locale: Locale }>('/api/users/locale', { user, locale: next });
  locale.current = res.locale;
}

const FIGURE = /^(-?)(\d+)\.(\d{2})$/;

/**
 * A figure as the user's locale shows it: under de, a text that is wholly a number with two decimals is
 * shown as 1.234,56; any other text, and every text under en, is shown as it is.
 */
export function figure(text: string | number | null | undefined): string {
  const t = text === null || text === undefined ? '' : String(text);
  if (locale.current !== 'de') return t;
  const m = FIGURE.exec(t);
  if (m === null) return t;
  return `${m[1]}${m[2].replace(/\B(?=(\d{3})+$)/g, '.')},${m[3]}`;
}
