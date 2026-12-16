// Which columns of the people list the signed-in user's screen shows, saved per user and per sheet
// on the server. A column switched off has no cell at all; no figure or total depends on it.
//
//   import { columns, shows } from './columns.svelte';
//   shows('claimed')   // false once this user has switched the column off on this sheet

import { getJson, postJson } from './api/http';
import { session } from './session.svelte';

export const COLUMNS = [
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
export type Column = (typeof COLUMNS)[number];

export const columns = $state<{ hidden: string[] }>({ hidden: [] });

/** Whether this user's screen shows the column. */
export function shows(column: Column): boolean {
  return !columns.hidden.includes(column);
}

function path(): string {
  return `/api/user/columns/${encodeURIComponent(session.sheet)}`;
}

/** Re-reads the columns this user has switched off on the given sheet. */
export async function loadColumns(sheet: string): Promise<void> {
  const res = await getJson<{ hidden: string[] }>(`/api/user/columns/${encodeURIComponent(sheet)}`);
  columns.hidden = res.hidden;
}

/** Switches one column on or off; shown at once, and put back if the server refuses it. */
export async function setColumn(column: Column, shown: boolean): Promise<void> {
  const before = shows(column);
  columns.hidden = shown ? columns.hidden.filter((c) => c !== column) : [...columns.hidden.filter((c) => c !== column), column];
  try {
    await postJson<{ hidden: string[] }>(path(), { column, shown });
  } catch (e) {
    columns.hidden = before ? columns.hidden.filter((c) => c !== column) : [...columns.hidden.filter((c) => c !== column), column];
    throw e;
  }
}
