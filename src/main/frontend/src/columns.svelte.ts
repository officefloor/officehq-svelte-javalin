// The people-list columns the signed-in user has switched off. Kept per user by the store; only
// which cells the list shows changes — every total and figure is worked out as before.
import { postJson } from './api/http';

export const COLUMNS = [
  { key: 'claimed', label: 'Claimed' },
  { key: 'due-total', label: 'Due' },
  { key: 'statement-count', label: 'Statements' },
  { key: 'stated-total', label: 'Stated' },
  { key: 'statement-date', label: 'Stated on' },
  { key: 'overdue-count', label: 'Overdue' },
  { key: 'overdue-total', label: 'Overdue total' },
  { key: 'patrons', label: 'Patrons' },
  { key: 'backing', label: 'Backing' },
  { key: 'excess', label: 'Excess' },
  { key: 'hold', label: 'Hold' },
  { key: 'retired', label: 'Retired' },
  { key: 'terms', label: 'Terms' },
  { key: 'contact', label: 'Contact' },
  { key: 'aliases', label: 'Aliases' },
] as const;
export type Column = (typeof COLUMNS)[number]['key'];

export const columns = $state<{ hidden: Column[] }>({ hidden: [] });

/** Whether the people list shows `key`'s cells. */
export function shows(key: Column): boolean {
  return !columns.hidden.includes(key);
}

let saving: Promise<unknown> = Promise.resolve();

/** Switch `key` on or off for `user`, saved in the store; the screen follows at once. */
export function setColumn(user: string, key: Column, on: boolean): Promise<unknown> {
  const next = on ? columns.hidden.filter((c) => c !== key) : [...columns.hidden.filter((c) => c !== key), key];
  columns.hidden = next;
  // Saves go one after another so the last choice is what the store keeps.
  saving = saving.catch(() => undefined).then(() => postJson('/api/users/columns', { user, hidden: next }));
  return saving;
}
