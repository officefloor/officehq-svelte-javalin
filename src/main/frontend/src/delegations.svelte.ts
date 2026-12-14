// The active sheet's delegations of the steward role: a steward delegates it to a user for a
// from-date and a to-date, inclusive, by the sheet's today. While the sheet's today is inside the
// range the user acts as a steward (the server applies it). Re-read whenever a sheet is loaded.
import { getJson, postJson } from './api/http';

export type Delegation = { id: number; user: string; from: string; to: string; by: string };

export const delegations = $state<{ sheet: string | null; list: Delegation[] }>({ sheet: null, list: [] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/delegations`;
}

export async function loadDelegations(sheet: string): Promise<void> {
  delegations.sheet = sheet;
  delegations.list = [];
  const list = await getJson<Delegation[]>(base(sheet));
  if (delegations.sheet === sheet) delegations.list = list;
}

/** Delegates the steward role to a user; a blank from-date is the sheet's today. */
export async function delegate(sheet: string, user: string, from: string, to: string): Promise<void> {
  const d = await postJson<Delegation>(base(sheet), { user, from, to });
  if (delegations.sheet === sheet) delegations.list = [...delegations.list, d];
}
