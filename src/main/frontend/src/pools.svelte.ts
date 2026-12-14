// The active sheet's pools, in the order added, each with its members (a person and a share
// percent). Re-read whenever a sheet is loaded.
import { getJson, postJson } from './api/http';
import { people } from './people.svelte';

export type PoolMember = { personId: number; name: string; share: string; retired: boolean };
export type Pool = { name: string; members: PoolMember[]; totalShare: string; balanced: boolean };

export const pools = $state<{ sheet: string | null; list: Pool[] }>({ sheet: null, list: [] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}`;
}

/** A share as kept: at most two decimals, more than 0.00 and at most 100.00; null when it is not. */
export function parseShare(text: string): string | null {
  const t = text.trim();
  if (!/^\d{1,3}(\.\d{1,2})?$/.test(t)) return null;
  const cents = Math.round(Number(t) * 100);
  if (cents <= 0 || cents > 10000) return null;
  return (cents / 100).toFixed(2);
}

/** Whether a member counts as retired: a retirement date set, whatever the date. */
function retired(m: PoolMember): boolean {
  const p = people.list.find((x) => x.id === m.personId);
  return p ? p.retiredFrom !== null : m.retired;
}

/** A pool's total share, a retired member's share counting as 0.00; balanced at exactly 100.00. */
export function poolTotal(pool: Pool): { total: string; balanced: boolean } {
  const cents = pool.members
    .filter((m) => !retired(m))
    .reduce((sum, m) => sum + Math.round(Number(m.share) * 100), 0);
  return { total: (cents / 100).toFixed(2), balanced: cents === 10000 };
}

export async function loadPools(sheet: string): Promise<void> {
  pools.sheet = sheet;
  pools.list = [];
  const list = await getJson<Pool[]>(`${base(sheet)}/pools`);
  if (pools.sheet === sheet) pools.list = list;
}

function replace(sheet: string, p: Pool): void {
  if (pools.sheet !== sheet) return;
  const i = pools.list.findIndex((x) => x.name === p.name);
  pools.list = i < 0 ? [...pools.list, p] : pools.list.map((x, j) => (j === i ? p : x));
}

/** Adds a pool; a blank name, or one already used, is refused. */
export async function addPool(sheet: string, name: string): Promise<void> {
  replace(sheet, await postJson<Pool>(`${base(sheet)}/pools`, { name }));
}

/** Adds a person to a pool with a share; a person already in it, or a bad share, is refused. */
export async function addPoolMember(sheet: string, pool: string, personId: number, share: string): Promise<void> {
  replace(sheet, await postJson<Pool>(`${base(sheet)}/pool-members`, { pool, personId, share }));
}
