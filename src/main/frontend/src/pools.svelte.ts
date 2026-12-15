// The active sheet's pools, in the order they were added. A pool has members — people of the sheet, each
// with a share percent; a retired member's share counts as 0.00 toward the pool's total, and the pool is
// balanced when the total is exactly 100.00. A member may instead be another pool (personId null, pool its
// name): a pool is in at most one pool, never contains itself, and a chain of pools is at most three deep.
// A membership may carry a from-date and a to-date (optional; to never before from).
import { getJson, postJson } from './api/http';
import { session } from './session.svelte';

export type PoolMember = { personId: number | null; pool: string | null; name: string; share: string; retired: boolean;
  from: string | null; to: string | null };
export type Pool = { name: string; members: PoolMember[]; totalShare: string; balanced: boolean };

export const pools = $state<{ sheet: string | null; list: Pool[] }>({ sheet: null, list: [] });

/** Re-read the pools of `sheet` from the store; a reply for a sheet no longer active is dropped. */
export async function loadPools(sheet: string): Promise<void> {
  if (pools.sheet !== sheet) {
    pools.sheet = sheet;
    pools.list = [];
  }
  const list = await getJson<Pool[]>(`/api/sheets/${encodeURIComponent(sheet)}/pools`);
  if (session.sheet === sheet) {
    pools.sheet = sheet;
    pools.list = list;
  }
}

/** Add a pool named `name` (trimmed); a blank name or one already used is refused (rejects). */
export async function addPool(name: string): Promise<void> {
  const sheet = session.sheet;
  const p = await postJson<Pool>('/api/pools', { sheet, user: session.user, name });
  if (pools.sheet !== sheet || pools.list.some((x) => x.name === p.name)) return;
  pools.list.push(p);
}

/**
 * Add a member to a pool with a share: a person (by id) or another pool (by name). A person already in it, a
 * pool already in a pool, one that would contain itself, a chain more than three deep or a bad share is
 * refused (rejects).
 */
export async function addPoolMember(pool: string, member: { personId: number } | { pool: string }, share: string,
  from: string | null = null, to: string | null = null): Promise<void> {
  const sheet = session.sheet;
  const p = await postJson<Pool>('/api/pool-members', {
    sheet,
    user: session.user,
    pool,
    personId: 'personId' in member ? member.personId : null,
    memberPool: 'pool' in member ? member.pool : null,
    share,
    from,
    to,
  });
  if (pools.sheet !== sheet) return;
  const i = pools.list.findIndex((x) => x.name === p.name);
  if (i >= 0) pools.list[i] = p;
}
