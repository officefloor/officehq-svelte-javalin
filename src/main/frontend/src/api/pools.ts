import { getJson, postJson } from './http';

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/pools`;
}

/** A pool's member: a person of the sheet with a share percent. */
export interface PoolMember {
  personId: number;
  name: string;
  /** Two decimals. */
  share: string;
  /** Whether the person was retired when the pool was read: their share then counts as 0.00. */
  retired: boolean;
}

export interface Pool {
  id: number;
  name: string;
  /** In the order they were added. */
  members: PoolMember[];
  /** The members' shares summed, a retired member's counting 0.00; two decimals. */
  totalShare: string;
  /** Whether the total is exactly 100.00. */
  balanced: boolean;
}

/** The sheet's pools, in the order they were added. */
export function getPools(sheet: string): Promise<Pool[]> {
  return getJson<Pool[]>(base(sheet));
}

/** Add a pool (name trimmed); answers the pools as they now are. A blank or used name is refused. */
export function addPool(sheet: string, name: string): Promise<Pool[]> {
  return postJson<Pool[]>(base(sheet), { name });
}

/** Add a person to a pool with a share; answers the pools as they now are. A person already in
 *  the pool, or a share not more than 0.00 and at most 100.00 with two decimals, is refused. */
export function addPoolMember(sheet: string, poolId: number, personId: number, share: string): Promise<Pool[]> {
  return postJson<Pool[]>(`${base(sheet)}/${poolId}/members`, { personId, share });
}

/** A share percent as typed: more than 0.00, at most 100.00, with at most two decimals. */
export const SHARE = /^\d{1,3}(\.\d{1,2})?$/;

/** A pool's total share in hundredths, a retired member's share counting 0.00. */
export function totalHundredths(members: PoolMember[], retired: (m: PoolMember) => boolean): number {
  return members.reduce((sum, m) => sum + (retired(m) ? 0 : Math.round(Number(m.share) * 100)), 0);
}
