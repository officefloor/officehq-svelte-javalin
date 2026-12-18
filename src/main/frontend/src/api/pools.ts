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
  /** Their cut of the pot, two decimals, as read; null when the pool has no cuts. */
  cut: string | null;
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
  /** The sheet's pot, two decimals, or null for none. */
  pot: string | null;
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

/** Hundredths of a two-decimal amount, exactly. */
function hundredths(amount: string): bigint {
  const [whole, frac = ''] = amount.trim().split('.');
  return BigInt(whole) * 100n + BigInt((frac + '00').slice(0, 2));
}

function money(h: bigint): string {
  const sign = h < 0n ? '-' : '';
  const a = h < 0n ? -h : h;
  return `${sign}${a / 100n}.${String(a % 100n).padStart(2, '0')}`;
}

/** pot × share / 100 in hundredths, rounded half to even (both are in hundredths). */
function cutOf(pot: bigint, share: bigint): bigint {
  const n = pot * share;
  const q = n / 10000n;
  const r = n % 10000n;
  return r * 2n > 10000n || (r * 2n === 10000n && q % 2n === 1n) ? q + 1n : q;
}

/** The members' cuts of the pot, by person id, two decimals: each the pot times their share over
 *  100 rounded half to even (0.00 when retired), the remainder to the largest share (the earliest
 *  added on a tie), so they total the pot. Null when there is no pot or the pool is unbalanced. */
export function cuts(pot: string | null, members: PoolMember[], retired: (m: PoolMember) => boolean): Map<number, string> | null {
  if (pot === null || totalHundredths(members, retired) !== 10000) return null;
  const p = hundredths(pot);
  const each = members.map((m) => (retired(m) ? 0n : cutOf(p, hundredths(m.share))));
  let largest = -1;
  members.forEach((m, i) => {
    if (!retired(m) && (largest < 0 || hundredths(m.share) > hundredths(members[largest].share))) largest = i;
  });
  if (largest >= 0) each[largest] += p - each.reduce((a, b) => a + b, 0n);
  return new Map(members.map((m, i) => [m.personId, money(each[i])]));
}
