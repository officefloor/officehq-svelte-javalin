// The active sheet's pools, in the order added, each with its members (a person and a share
// percent). Re-read whenever a sheet is loaded.
import { getJson, postJson } from './api/http';
import { people } from './people.svelte';
import { current } from './settings.svelte';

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

function cents(text: string): bigint {
  const [whole, frac = ''] = text.split('.');
  return BigInt(whole) * 100n + BigInt(frac.padEnd(2, '0').slice(0, 2));
}

function money(c: bigint): string {
  const s = c < 0n ? '-' : '';
  const a = c < 0n ? -c : c;
  return `${s}${a / 100n}.${String(a % 100n).padStart(2, '0')}`;
}

/** Each member's cut of the sheet's pot, by person id: the pot times their share divided by 100,
 *  rounded half to even to two decimals (a retired member's is 0.00), the remainder going to the
 *  member with the largest share (the earliest added on a tie) so the cuts total exactly the pot.
 *  Empty for an unbalanced pool, or with no pot. */
export function poolCuts(pool: Pool): Map<number, string> {
  const out = new Map<number, string>();
  const pot = current('pot');
  if (pot === null || pot === undefined || !poolTotal(pool).balanced) return out;
  const potCents = cents(pot);
  const raw = new Map<number, bigint>();
  let sum = 0n;
  let top: PoolMember | null = null;
  for (const m of pool.members) {
    if (retired(m)) {
      raw.set(m.personId, 0n);
      continue;
    }
    const share = cents(m.share);
    const n = potCents * share; // in ten-thousandths of a cent
    let q = n / 10000n;
    const r = n % 10000n;
    if (r * 2n > 10000n || (r * 2n === 10000n && q % 2n === 1n)) q += 1n;
    raw.set(m.personId, q);
    sum += q;
    if (top === null || share > cents(top.share)) top = m;
  }
  if (top !== null) raw.set(top.personId, raw.get(top.personId)! + (potCents - sum));
  for (const [id, c] of raw) out.set(id, money(c));
  return out;
}

export async function loadPools(sheet: string): Promise<void> {
  pools.sheet = sheet;
  pools.list = [];
  const list = await getJson<Pool[]>(`${base(sheet)}/pools`);
  if (pools.sheet === sheet) pools.list = list;
}

/** Re-reads the sheet's pools in place, after a change the server applied to their members. */
export async function refreshPools(sheet: string): Promise<void> {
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
