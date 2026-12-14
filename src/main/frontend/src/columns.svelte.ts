// The column chooser: which columns of the people list this user's screen shows. Saved per user
// and sheet on the server; only this user's screen changes.
import { getJson, putJson } from './api/http';

export const COLUMNS = [
  'claimed',
  'due-total',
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
  'excess',
] as const;

export type Column = (typeof COLUMNS)[number];

export const columns = $state<{ hidden: string[] }>({ hidden: [] });

/** Whether this user's screen shows the column. */
export function shown(column: Column): boolean {
  return !columns.hidden.includes(column);
}

// Saves run one after another, and a load waits for them, so a re-load shows what was chosen.
let pending: Promise<unknown> = Promise.resolve();
let sheetId: string | null = null;

export async function loadColumns(sheet: string): Promise<void> {
  sheetId = sheet;
  await pending.catch(() => undefined);
  const res = await getJson<{ hidden: string[] }>(`/api/user/columns/${encodeURIComponent(sheet)}`);
  if (sheetId === sheet) columns.hidden = res.hidden;
}

export function setShown(column: Column, on: boolean): void {
  const sheet = sheetId;
  if (sheet === null) return;
  columns.hidden = on ? columns.hidden.filter((c) => c !== column) : [...columns.hidden.filter((c) => c !== column), column];
  pending = pending
    .catch(() => undefined)
    .then(() => putJson(`/api/user/columns/${encodeURIComponent(sheet)}`, { column, shown: on }));
}
