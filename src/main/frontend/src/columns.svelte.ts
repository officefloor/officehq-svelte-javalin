// The people-list columns each user chooses to show on their screen. A column switched off has
// no cell at all; no figure is affected. Kept per signed-in user in this browser.
//
//   import { COLUMNS, columnShown, setColumnShown } from './columns.svelte';

import { session } from './session.svelte';

/** The columns that can be switched off, by id, with the label the chooser shows. */
export const COLUMNS: { id: string; label: string }[] = [
  { id: 'claimed', label: 'Claimed' },
  { id: 'due-total', label: 'Due' },
  { id: 'excess', label: 'Excess' },
  { id: 'statement-count', label: 'Statements' },
  { id: 'stated-total', label: 'Stated' },
  { id: 'statement-date', label: 'Stated on' },
  { id: 'overdue-count', label: 'Overdue' },
  { id: 'overdue-total', label: 'Overdue due' },
  { id: 'patrons', label: 'Patrons' },
  { id: 'backing', label: 'Backing' },
  { id: 'hold', label: 'Hold' },
  { id: 'retired', label: 'Retired' },
  { id: 'terms', label: 'Terms' },
  { id: 'contact', label: 'Contact' },
  { id: 'aliases', label: 'Aliases' },
];

// user -> ids of the columns that user has switched off
const hidden = $state<Record<string, string[]>>({});

function key(user: string): string {
  return `officehq.columns.${user}`;
}

function hiddenFor(user: string): string[] {
  if (user in hidden) return hidden[user];
  try {
    const ids = JSON.parse(localStorage.getItem(key(user)) ?? '[]');
    return Array.isArray(ids) ? ids : [];
  } catch {
    return [];
  }
}

/** Whether the signed-in user's screen shows the column. */
export function columnShown(id: string): boolean {
  return !hiddenFor(session.user).includes(id);
}

/** Switch a column on or off for the signed-in user's screen. */
export function setColumnShown(id: string, on: boolean): void {
  const user = session.user;
  const rest = hiddenFor(user).filter((c) => c !== id);
  hidden[user] = on ? rest : [...rest, id];
  try { localStorage.setItem(key(user), JSON.stringify(hidden[user])); } catch { /* not kept */ }
}
