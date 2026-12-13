// The columns of the people list the signed-in user's screen shows. Shared reactive state.
// Switching a column off removes its cell from every row; no figure, total or audit line changes.
import { postJson } from './api/http';
import { session } from './session.svelte';

export const COLUMNS = [
  'claimed', 'due-total', 'statement-count', 'stated-total', 'statement-date', 'overdue-count',
  'overdue-total', 'patrons', 'backing', 'hold', 'retired', 'terms', 'contact', 'aliases', 'excess',
] as const;
export type Column = (typeof COLUMNS)[number];

export const columns = $state({ hidden: [] as string[] });

/** Whether the user's screen shows this column. */
export function shows(column: Column): boolean {
  return !columns.hidden.includes(column);
}

/** Switches one column on or off for the signed-in user; the screen follows at once and the choice
 *  is saved for them. */
export async function setColumnShown(column: Column, shown: boolean): Promise<void> {
  const user = session.user;
  columns.hidden = shown ? columns.hidden.filter((c) => c !== column)
      : columns.hidden.includes(column) ? columns.hidden : [...columns.hidden, column];
  await postJson('/api/columns', { column, shown }, user);
}
