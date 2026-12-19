// The signed-in user's locale, shared across the app: how the screen shows that user's figures.
//
//   import { locale, fig } from './state/locale.svelte';
//   locale.value   // 'en' (the default) or 'de'; saved per user, read when the user signs in
//   fig(text)      // a shown value in the user's locale: a text that is wholly a number with two
//                  // decimals (1234.56) is shown as is under en, as 1.234,56 under de; anything
//                  // else is shown as it is.
//
// Only what the screen shows goes through fig: entries are typed with a dot, and exports and the
// audit are unchanged.

export type Locale = 'en' | 'de';

export const LOCALES: Locale[] = ['en', 'de'];

export const locale = $state<{ value: Locale }>({ value: 'en' });

const FIGURE = /^(-?)(\d+)\.(\d{2})$/;

export function fig(v: string | number | null | undefined): string {
  const text = v == null ? '' : String(v);
  if (locale.value !== 'de') return text;
  const m = FIGURE.exec(text);
  if (!m) return text;
  return `${m[1]}${m[2].replace(/\B(?=(\d{3})+(?!\d))/g, '.')},${m[3]}`;
}
