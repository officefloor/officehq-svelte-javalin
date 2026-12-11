import { getJson, postJson } from './http';

/** A member of a pool: the person, their name, their share (two decimals), whether retired, and
 *  their cut of the sheet's pot (two decimals; blank when the pool is unbalanced or there is no pot). */
export interface PoolMember {
  personId: number;
  name: string;
  share: string;
  retired: boolean;
  cut: string;
}

/** A pool on the sheet, its members in the order they were added, and its total as the store
 *  worked it out (a retired member's share counts as 0.00). */
export interface Pool {
  id: number;
  name: string;
  members: PoolMember[];
  totalShare: string;
  balanced: boolean;
}

function base(sheetId: string): string {
  return `/api/sheets/${encodeURIComponent(sheetId)}/pools`;
}

/** The sheet's pools, in the order they were added. */
export function listPools(sheetId: string): Promise<Pool[]> {
  return getJson<Pool[]>(base(sheetId));
}

/** Add a pool; refused when blank or the name is already used. Answers the pool added. */
export function addPool(sheetId: string, name: string): Promise<Pool> {
  return postJson<Pool>(base(sheetId), { name });
}

/** Add a person to a pool with a share; refused when already in it or the share is bad. Answers the pool. */
export function addPoolMember(sheetId: string, poolId: number, personId: number, share: string): Promise<Pool> {
  return postJson<Pool>(`${base(sheetId)}/${poolId}/members`, { personId, share });
}

/** Hundredths of a percent from a share with at most two decimals, more than 0.00 and at most
 *  100.00; null when it is not one. */
export function parseShare(text: string): number | null {
  const m = /^(\d{1,3})(?:\.(\d{1,2}))?$/.exec(text.trim());
  if (!m) return null;
  const v = Number(m[1]) * 100 + Number((m[2] ?? '').padEnd(2, '0'));
  return v > 0 && v <= 10000 ? v : null;
}

/** Hundredths of a percent as two decimals. */
export function formatShare(hundredths: number): string {
  return `${Math.floor(hundredths / 100)}.${String(hundredths % 100).padStart(2, '0')}`;
}
