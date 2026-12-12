// The people-list columns the signed-in user's screen shows: every column unless they switched it
// off. Kept per user by the server; only which cells are on screen changes, never a figure.
import { postJson } from '../api/http';

export const PEOPLE_COLUMNS = [
  'claimed',
  'due-total',
  'excess',
  'statement-count',
  'stated-total',
  'statement-date',
  'overdue-count',
  'overdue-total',
  'patrons',
  'backing',
  'hold',
  'retired',
  'terms',
  'contact',
  'aliases',
] as const;
export type PeopleColumn = (typeof PEOPLE_COLUMNS)[number];

export const columns = $state<{ hidden: string[] }>({ hidden: [] });

/** Whether the user's screen shows the column. */
export function showsColumn(column: PeopleColumn): boolean {
  return !columns.hidden.includes(column);
}

/** Take the user's hidden columns as the server holds them (at sign-in). */
export function useColumns(hidden: string[] | undefined): void {
  columns.hidden = hidden ?? [];
}

/** Show or hide one column on the signed-in user's screen, and keep the choice. */
export async function setColumnShown(column: PeopleColumn, shown: boolean): Promise<void> {
  columns.hidden = shown ? columns.hidden.filter((c) => c !== column) : [...columns.hidden.filter((c) => c !== column), column];
  const res = await postJson<{ hidden: string[] }>('/api/columns', { column, shown });
  useColumns(res.hidden);
}
