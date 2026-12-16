// The active sheet's delegations of the steward role: a steward delegates it to a user for a
// from-date and a to-date, inclusive, by the sheet's today. While the sheet's today is inside the
// range the user acts as a steward, and the audit lines of their changes name the steward.
import { getJson, postJson } from './api/http';

export type Delegation = { id: number; user: string; from: string; to: string; by: string };

export const delegations = $state<{ list: Delegation[] }>({ list: [] });

const DATE = /^\d{4}-\d{2}-\d{2}$/;

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/delegations`;
}

export async function loadDelegations(sheet: string): Promise<void> {
  delegations.list = await getJson<Delegation[]>(base(sheet));
}

export function clearDelegations(): void {
  delegations.list = [];
}

/** Whether the delegation holds the date (YYYY-MM-DD). */
export function activeOn(d: Delegation, date: string | null): boolean {
  return date !== null && d.from <= date && date <= d.to;
}

/** Delegate the steward role; a blank date is the sheet's today. */
export async function delegate(sheet: string, f: { user: string; from: string; to: string }): Promise<void> {
  const user = f.user.trim();
  const from = f.from.trim();
  const to = f.to.trim();
  if (!user) throw new Error('Enter the user to delegate to.');
  if (from !== '' && !DATE.test(from)) throw new Error('Enter the from-date as YYYY-MM-DD.');
  if (to !== '' && !DATE.test(to)) throw new Error('Enter the to-date as YYYY-MM-DD.');
  delegations.list = await postJson<Delegation[]>(base(sheet), { user, from, to });
}
