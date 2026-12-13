// The pools of the active sheet, in the order they were added. Shared reactive state.
import { getJson, postJson } from './api/http';
import { session } from './session.svelte';

/** A pool member: a person of the sheet and their share percent (two decimals). A retired member
 *  (one with a retirement date set, whatever the date) counts 0.00 toward the pool's total. `cut` is
 *  their two-decimal cut of the sheet's pot, as the store works it out; null in an unbalanced pool or
 *  when the sheet has no pot. */
export type PoolMember = { personId: number; name: string; share: string; retired: boolean; cut: string | null };

/** A pool: `totalShare` is its members' shares added up (retired members' as 0.00), and it is
 *  `balanced` when that total is exactly 100.00. */
export type Pool = { name: string; totalShare: string; balanced: boolean; members: PoolMember[] };

/** A share percent as typed: digits with up to two decimals. */
export const SHARE = /^\d{1,3}(\.\d{1,2})?$/;

export const pools = $state({ sheet: '', list: [] as Pool[] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/pools`;
}

/** Re-read the pools of `sheet` from the store. A reply for a sheet no longer active is dropped. */
export async function loadPools(sheet: string): Promise<void> {
  if (pools.sheet !== sheet) {
    pools.sheet = sheet;
    pools.list = [];
  }
  if (!sheet) return;
  const list = await getJson<Pool[]>(base(sheet));
  if (session.sheet === sheet) pools.list = list;
}

/** Adds a pool; the store refuses a blank or repeated name. */
export async function addPool(name: string): Promise<void> {
  const sheet = session.sheet;
  const p = await postJson<Pool>(base(sheet), { name }, session.user);
  if (session.sheet === sheet && !pools.list.some((x) => x.name === p.name)) pools.list.push(p);
}

/** Adds a person to a pool with a share; the store refuses a person already in it or a bad share. */
export async function addPoolMember(pool: string, personId: number, share: string): Promise<void> {
  const sheet = session.sheet;
  await postJson<void>(`${base(sheet)}/members`, { pool, personId, share }, session.user);
  await loadPools(sheet);
}
