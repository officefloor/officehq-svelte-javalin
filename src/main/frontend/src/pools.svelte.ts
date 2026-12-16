// The active sheet's pools: each has a unique name and members, people of the sheet with a share
// percent. A pool is balanced when its members' shares total exactly 100.00, a retired member's
// share counting as 0.00. Each member of a balanced pool is shown a cut of the sheet's pot.
import { getJson, postJson } from './api/http';
import { people, retired } from './people.svelte';
import { settings } from './settings.svelte';

export type PoolMember = { personId: number; name: string; share: string };
export type Pool = { id: number; name: string; members: PoolMember[] };

export const pools = $state<{ list: Pool[] }>({ list: [] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/pools`;
}

export async function loadPools(sheet: string): Promise<void> {
  pools.list = await getJson<Pool[]>(base(sheet));
}

export function clearPools(): void {
  pools.list = [];
}

/** Add a pool (trimmed); a blank name, or one already used, is refused. */
export async function addPool(sheet: string, name: string): Promise<void> {
  const value = name.trim();
  if (!value) throw new Error("Enter the pool's name.");
  if (pools.list.some((p) => p.name === value)) throw new Error(`There is already a pool named ${value}.`);
  pools.list = await postJson<Pool[]>(base(sheet), { name: value });
}

/** Add a person to a pool with a share percent (more than 0.00, at most 100.00, two decimals). */
export async function addPoolMember(sheet: string, pool: Pool, personId: number | null, share: string): Promise<void> {
  if (personId === null) throw new Error('Choose the person to add.');
  const value = share.trim();
  if (!/^\d{1,3}(\.\d{1,2})?$/.test(value)) throw new Error('Enter the share as a percent with up to two decimals.');
  const cents = toCents(value);
  if (cents <= 0 || cents > 10000) throw new Error('The share must be more than 0.00 and at most 100.00.');
  if (pool.members.some((m) => m.personId === personId)) throw new Error('That person is already in the pool.');
  pools.list = await postJson<Pool[]>(`${base(sheet)}/${pool.id}/members`, { personId, share: value });
}

function toCents(value: string): number {
  const [whole, frac = ''] = value.split('.');
  return Number(whole) * 100 + Number(frac.padEnd(2, '0'));
}

/** The member's share in force, in hundredths of a percent: a retired member's counts as 0.00. */
function shareCents(m: PoolMember): number {
  const person = people.list.find((p) => p.id === m.personId);
  return person && retired(person) ? 0 : toCents(m.share);
}

/** The pool's total share, in cents: a retired member's share counts as 0.00. */
export function totalCents(pool: Pool): number {
  return pool.members.reduce((sum, m) => sum + shareCents(m), 0);
}

/** n / d rounded half to even (n at least 0, d more than 0). */
function divHalfEven(n: bigint, d: bigint): bigint {
  const q = n / d;
  const twice = (n % d) * 2n;
  return twice > d || (twice === d && q % 2n === 1n) ? q + 1n : q;
}

/** Each member's cut of the sheet's pot (two decimals), by person id; null when the pool is not
 *  balanced or there is no pot. A member's cut is the pot times their share divided by 100, rounded
 *  half to even to two decimals (a retired member's is 0.00); the pot less the cuts added up goes to
 *  the member with the largest share, the earliest added on a tie, so the cuts total the pot. */
export function cuts(pool: Pool): Map<number, string> | null {
  const pot = settings.pot.trim();
  if (pot === '' || totalCents(pool) !== 10000) return null;
  const potCents = BigInt(toCents(pot));
  const out = new Map<number, bigint>();
  let rest = potCents;
  let largest: PoolMember | undefined;
  for (const m of pool.members) {
    const share = shareCents(m);
    const cut = divHalfEven(potCents * BigInt(share), 10000n);
    out.set(m.personId, cut);
    rest -= cut;
    if (largest === undefined || share > shareCents(largest)) largest = m;
  }
  if (largest !== undefined) out.set(largest.personId, (out.get(largest.personId) ?? 0n) + rest);
  return new Map([...out].map(([id, c]) => [id, formatBig(c)]));
}

function formatBig(cents: bigint): string {
  const sign = cents < 0n ? '-' : '';
  const abs = cents < 0n ? -cents : cents;
  return `${sign}${abs / 100n}.${String(abs % 100n).padStart(2, '0')}`;
}

export function formatCents(cents: number): string {
  return `${Math.floor(cents / 100)}.${String(cents % 100).padStart(2, '0')}`;
}
