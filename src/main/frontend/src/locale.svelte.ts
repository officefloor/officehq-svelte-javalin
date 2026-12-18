// The signed-in user's locale: how the screen shows figures to them. Entries are always typed with a
// dot, and exports and the server's records are unchanged; only what the screen shows follows it.
//
//   import { locale, fig, showCents } from './locale.svelte';
//   locale.current       // 'en' (the default) or 'de'
//   fig('1234.56')       // '1234.56' under en, '1.234,56' under de; any other text unchanged
//   showCents(123456)    // the same, from whole cents
import { formatCents } from './money';

export const LOCALES = ['en', 'de'] as const;
export type Locale = (typeof LOCALES)[number];

export const locale = $state<{ current: Locale }>({ current: 'en' });

const FIGURE = /^(-?)(\d+)\.(\d{2})$/;

/** A value as the screen shows it: a number with two decimals in the user's locale, anything else as it is. */
export function fig(value: unknown): string {
  if (value === null || value === undefined) return '';
  const text = String(value);
  if (locale.current !== 'de') return text;
  const m = FIGURE.exec(text);
  if (!m) return text;
  const [, sign, whole, frac] = m;
  return `${sign}${whole.replace(/\B(?=(\d{3})+(?!\d))/g, '.')},${frac}`;
}

/** Whole cents as the screen shows them (see {@link fig}). */
export function showCents(total: number): string {
  return fig(formatCents(total));
}
