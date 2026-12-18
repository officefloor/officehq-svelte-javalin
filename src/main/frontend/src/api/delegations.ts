import { getJson, postJson } from './http';

/** A delegation of the steward role to a user, from a from-date to a to-date (YYYY-MM-DD), inclusive. */
export interface Delegation {
  id: number;
  user: string;
  from: string;
  to: string;
  /** The steward who delegated. */
  by: string;
}

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/delegations`;
}

export function getDelegations(sheet: string): Promise<Delegation[]> {
  return getJson<Delegation[]>(base(sheet));
}

/** Delegate the steward role (a blank date is the sheet's today); answers the delegations as they now are. */
export function delegate(sheet: string, f: { user: string; from: string; to: string }): Promise<Delegation[]> {
  return postJson<Delegation[]>(base(sheet), f);
}
