// Which columns of the people list the signed-in user's screen shows. Each user chooses their own;
// it is saved per user and re-read on sign-in and on every sheet load.
//
//   import { shows } from './columns.svelte';
//   {#if shows('claimed')}<td data-testid="person-claimed">…</td>{/if}
import { loadColumns, saveColumns } from './api/user';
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

export const columns = $state({ hidden: [] as string[] });

/** Whether the people list shows this column on the signed-in user's screen. */
export function shows(column: Column): boolean {
  return !columns.hidden.includes(column);
}

// Saves run one after another, and a read waits for them, so a read never undoes a newer choice.
let pending: Promise<unknown> = Promise.resolve();
let unsaved = 0;

/** Switches a column on or off for the signed-in user, at once on screen, then in the store. */
export function setShown(column: Column, shown: boolean): Promise<void> {
  const hidden = COLUMNS.filter((c) => (c === column ? !shown : columns.hidden.includes(c)));
  columns.hidden = hidden;
  unsaved += 1;
  const save = pending.then(() => saveColumns(hidden)).catch(() => undefined).finally(() => {
    unsaved -= 1;
  });
  pending = save;
  return save.then(() => undefined);
}

/** Re-reads the signed-in user's columns from the store. */
export async function readColumns(): Promise<void> {
  const user = session.user;
  await pending;
  try {
    const { hidden } = await loadColumns();
    if (session.user === user && unsaved === 0) columns.hidden = hidden;
  } catch {
    // keep the columns shown
  }
}

/** Forgets the columns of the user signing out: every column shows until the next user's are read. */
export function resetColumns(): void {
  columns.hidden = [];
}
