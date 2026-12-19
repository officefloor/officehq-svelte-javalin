// The people-list columns the signed-in user's screen shows, shared across the app.
//
//   import { columns, shows } from './state/columns.svelte';
//   columns.hidden    // the column keys switched off; saved per user, read when the user signs in
//   shows('claimed')  // whether the people list shows that column's cell
//
// Only the people list's cells follow it: totals, the header, the summary and every other figure
// are unaffected.

export const COLUMNS = [
  'claimed', 'due-total', 'statement-count', 'stated-total', 'statement-date', 'overdue-count',
  'overdue-total', 'patrons', 'backing', 'excess', 'hold', 'retired', 'terms', 'contact', 'aliases',
] as const;

export type Column = (typeof COLUMNS)[number];

export const columns = $state<{ hidden: string[] }>({ hidden: [] });

export function shows(col: Column): boolean {
  return !columns.hidden.includes(col);
}
