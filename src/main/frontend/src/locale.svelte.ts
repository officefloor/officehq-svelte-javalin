// The signed-in user's locale, and how figures are shown under it.
//
//   import { fig } from './locale.svelte';
//   {fig(claim.amount)}   // "1234.56" under en, "1.234,56" under de; any other text as it is
//
// Only what the screen shows is localised: entries are still typed with a dot, and exports and
// audit lines keep the dotted form.
import { session } from './session.svelte';

export const LOCALES = ['en', 'de'] as const;
export type Locale = (typeof LOCALES)[number];

/** A figure (a number with two decimals) as the user's locale shows it; any other text unchanged. */
export function fig(value: string | number | null | undefined): string {
  const text = value === null || value === undefined ? '' : String(value);
  if (session.locale !== 'de') return text;
  const m = /^(-?)(\d+)\.(\d{2})$/.exec(text);
  if (m === null) return text;
  return `${m[1]}${m[2].replace(/\B(?=(\d{3})+(?!\d))/g, '.')},${m[3]}`;
}
