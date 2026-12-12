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

function halfEvenDiv(n: bigint, d: bigint): bigint {
  const q = n / d;
  const r2 = (n % d) * 2n;
  return r2 > d || (r2 === d && q % 2n === 1n) ? q + 1n : q;
}

/** Each member's cut of the pot (two decimals), by person id, in a balanced pool; null when the pool
 *  is unbalanced or there is no pot. A member's cut is the pot times their share / 100, rounded half
 *  to even; a retired member cuts 0.00. The remainder (the pot minus the cuts) goes to the member with
 *  the largest share, the earliest added on a tie, so the cuts total exactly the pot. */
export function poolCuts(pool: Pool, pot: string, retired: (m: PoolMember) => boolean): Map<number, string> | null {
  if (pot.trim() === '' || poolTotalCents(pool, retired) !== 10000) return null;
  const potCents = BigInt(Math.round(Number(pot) * 100));
  const cents = new Map<number, bigint>();
  let sum = 0n;
  let top: PoolMember | null = null;
  for (const m of pool.members) {
    if (retired(m)) {
      cents.set(m.personId, 0n);
      continue;
    }
    const share = BigInt(Math.round(Number(m.share) * 100));
    const cut = halfEvenDiv(potCents * share, 10000n);
    cents.set(m.personId, cut);
    sum += cut;
    if (top === null || Number(m.share) > Number(top.share)) top = m;
  }
  if (top !== null) cents.set(top.personId, cents.get(top.personId)! + potCents - sum);
  const out = new Map<number, string>();
  for (const [id, c] of cents) {
    const neg = c < 0n;
    const a = neg ? -c : c;
    out.set(id, `${neg ? '-' : ''}${a / 100n}.${String(a % 100n).padStart(2, '0')}`);
  }
  return out;
}
