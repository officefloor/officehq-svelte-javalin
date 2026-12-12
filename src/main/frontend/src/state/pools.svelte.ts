// The active sheet's pools, in the order added, each with its members (people of the sheet with a
// share percent) in the order added. Loaded with the sheet's people (people.svelte.ts).
import { getJson, postJson } from '../api/http';

export interface PoolMember {
  personId: number;
  /** The person's name when the server sent the pool. */
  name: string;
  /** The share percent, two decimals. */
  share: string;
  /** Whether the person was retired when the server sent the pool. */
  retired: boolean;
}

export interface Pool {
  name: string;
  members: PoolMember[];
  total: string;
  balanced: boolean;
}

export const pools = $state({ sheet: '', list: [] as Pool[] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/pools`;
}

export function fetchPools(sheet: string): Promise<Pool[]> {
  return getJson<Pool[]>(base(sheet));
}

function put(sheet: string, pool: Pool): void {
  if (pools.sheet !== sheet) return;
  const i = pools.list.findIndex((p) => p.name === pool.name);
  if (i >= 0) pools.list[i] = pool;
  else pools.list.push(pool);
}

/** Add a pool; rejects when refused (blank, or the name is taken). */
export async function addPool(name: string): Promise<void> {
  const sheet = pools.sheet;
  put(sheet, await postJson<Pool>(base(sheet), { name }));
}

/** Add a person to a pool with a share; rejects when refused (a bad share, or already in the pool). */
export async function addPoolMember(pool: string, personId: number, share: string): Promise<void> {
  const sheet = pools.sheet;
  put(sheet, await postJson<Pool>(`${base(sheet)}/${encodeURIComponent(pool)}/members`, { personId, share }));
}

/** The pool's total share in hundredths: a retired member's share counts as 0.00. `retired` tells
 *  whether a member is retired now. */
export function poolTotalCents(pool: Pool, retired: (m: PoolMember) => boolean): number {
  return pool.members.reduce((sum, m) => sum + (retired(m) ? 0 : Math.round(Number(m.share) * 100)), 0);
}
