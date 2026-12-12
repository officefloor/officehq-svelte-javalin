// The active sheet's pools, in the order added, each with its members (people of the sheet, or other
// pools of it, with a share percent) in the order added. Loaded with the sheet's people (people.svelte.ts).
import { getJson, postJson } from '../api/http';
import { sheetToday } from './session.svelte';

export interface PoolMember {
  /** The person, or null when the member is another pool. */
  personId: number | null;
  /** The member pool's name, or null when the member is a person. */
  pool: string | null;
  /** The person's (or member pool's) name when the server sent the pool. */
  name: string;
  /** The share percent, two decimals. */
  share: string;
  /** Whether the person was retired when the server sent the pool. */
  retired: boolean;
  /** The membership's from-date (yyyy-mm-dd, inclusive); null: from the beginning. */
  from: string | null;
  /** The membership's to-date (yyyy-mm-dd, inclusive); null: open-ended. */
  to: string | null;
}

export interface Pool {
  name: string;
  members: PoolMember[];
  total: string;
  balanced: boolean;
  /** Whether the pool is a crew of the sheet: its members are the crew's lead and members at equal
   *  shares, set by the crew (none are added to it as a pool). */
  crew: boolean;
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

/** Re-reads the sheet's pools (a crew's change changes the pool it is). */
export async function reloadPools(): Promise<void> {
  const sheet = pools.sheet;
  const list = await fetchPools(sheet);
  if (pools.sheet === sheet) pools.list = list;
}

/** Add a pool; rejects when refused (blank, or the name is taken). */
export async function addPool(name: string): Promise<void> {
  const sheet = pools.sheet;
  put(sheet, await postJson<Pool>(base(sheet), { name }));
}

/** A member's key, unique within a pool: the person id, or `pool:<name>` for a member pool. */
export function memberKey(m: PoolMember): string {
  return m.pool !== null ? `pool:${m.pool}` : String(m.personId);
}

/** Whether a membership's dates include the sheet's today; a member outside them is left out of
 *  its pool entirely: not in the total share, not in the balance, no cut. */
export function memberCurrent(m: PoolMember, today: string = sheetToday()): boolean {
  return (m.from === null || m.from <= today) && (m.to === null || today <= m.to);
}

/** Add a person or (`member` as `pool:<name>`) another pool to a pool with a share and optional
 *  from- and to-dates (blank: open); rejects when refused (a bad share or dates, already in the
 *  pool, or a pool nesting that is not allowed). */
export async function addPoolMember(pool: string, member: string, share: string, from = '', to = ''): Promise<void> {
  const sheet = pools.sheet;
  const dates = { from: from || null, to: to || null };
  const body = member.startsWith('pool:')
    ? { pool: member.slice(5), share, ...dates }
    : { personId: Number(member), share, ...dates };
  put(sheet, await postJson<Pool>(`${base(sheet)}/${encodeURIComponent(pool)}/members`, body));
}

/** The pool a pool is a member of, or undefined when it is a member of none. */
export function parentPool(list: Pool[], name: string): Pool | undefined {
  return list.find((p) => p.members.some((m) => m.pool === name));
}

/** Each pool's cuts by member key (see poolCuts), by pool name. A pool that is a member of none
 *  shares out the sheet's pot; a member pool shares out its cut in the pool above, so it has no cuts
 *  when the pool above has none. */
export function allPoolCuts(
  list: Pool[],
  pot: string,
  retired: (m: PoolMember) => boolean,
  held: (m: PoolMember) => boolean = () => false,
  today: string = sheetToday(),
): Map<string, Map<string, string> | null> {
  const out = new Map<string, Map<string, string> | null>();
  const cutsOf = (pool: Pool, seen: Set<string>): Map<string, string> | null => {
    if (out.has(pool.name)) return out.get(pool.name)!;
    if (seen.has(pool.name)) return null;
    seen.add(pool.name);
    const above = parentPool(list, pool.name);
    let own: string | null = pot;
    if (above) own = cutsOf(above, seen)?.get(`pool:${pool.name}`) ?? null;
    const cuts = own === null ? null : poolCuts(pool, own, retired, held, today);
    out.set(pool.name, cuts);
    return cuts;
  };
  for (const p of list) cutsOf(p, new Set());
  return out;
}

/** Each person's cut total in hundredths, by person id: their cuts across every pool they are a
 *  member of, added up; a pool that shows no cuts (see allPoolCuts) adds nothing. */
export function personCutCents(list: Pool[], pot: string, retired: (m: PoolMember) => boolean, held: (m: PoolMember) => boolean = () => false): Map<number, number> {
  const out = new Map<number, number>();
  const all = allPoolCuts(list, pot, retired, held);
  for (const pool of list) {
    const cuts = all.get(pool.name);
    if (!cuts) continue;
    for (const m of pool.members) {
      if (m.personId === null) continue;
      const cut = cuts.get(memberKey(m));
      if (cut === undefined) continue;
      out.set(m.personId, (out.get(m.personId) ?? 0) + Math.round(Number(cut) * 100));
    }
  }
  return out;
}

/** The pool's total share in hundredths: every member's share counts as given (a retired member's
 *  too), and a member whose dates do not include the sheet's today is left out. */
export function poolTotalCents(pool: Pool, today: string = sheetToday()): number {
  return pool.members.reduce((sum, m) => sum + (memberCurrent(m, today) ? Math.round(Number(m.share) * 100) : 0), 0);
}

function halfEvenDiv(n: bigint, d: bigint): bigint {
  const q = n / d;
  const r2 = (n % d) * 2n;
  return r2 > d || (r2 === d && q % 2n === 1n) ? q + 1n : q;
}

/** Each member's cut of the pot (two decimals), by member key (memberKey), in a balanced pool; null when the pool
 *  is unbalanced or there is no pot. A member whose dates do not include the sheet's today has no cut. A retired member, and a person with a hold in force on the sheet's
 *  today (`held`), cuts 0.00: their share is spread over the other members in proportion to those
 *  members' shares. Every other member has a cut: the pot times their share divided by the
 *  shares of the members with a cut, added up, rounded half to even. The remainder (the pot minus the
 *  cuts) goes to the member with the smallest non-zero cut, the latest added on a tie (a member whose cut
 *  is 0.00 gets none); when no cut is non-zero, to the last member with a cut. So the cuts total
 *  exactly the pot. When no member has a cut: a pool whose every member is retired has no cuts
 *  (null); otherwise (members held, or held and retired) each cuts 0.00. */
export function poolCuts(
  pool: Pool,
  pot: string,
  retired: (m: PoolMember) => boolean,
  held: (m: PoolMember) => boolean = () => false,
  today: string = sheetToday(),
): Map<string, string> | null {
  if (pot.trim() === '' || poolTotalCents(pool, today) !== 10000) return null;
  const potCents = BigInt(Math.round(Number(pot) * 100));
  const shareOf = (m: PoolMember): bigint => BigInt(Math.round(Number(m.share) * 100));
  const members = pool.members.filter((m) => memberCurrent(m, today));
  const cutting = members.filter((m) => m.pool !== null || (!retired(m) && !held(m)));
  if (cutting.length === 0 && members.every((m) => m.pool === null && retired(m))) return null;
  const denom = cutting.reduce((sum, m) => sum + shareOf(m), 0n);
  const cents = new Map<string, bigint>();
  for (const m of members) cents.set(memberKey(m), 0n);
  let sum = 0n;
  let target: PoolMember | null = null;
  let targetSize = 0n;
  for (const m of cutting) {
    const cut = halfEvenDiv(potCents * shareOf(m), denom);
    cents.set(memberKey(m), cut);
    sum += cut;
    const size = cut < 0n ? -cut : cut;
    if (size !== 0n && (targetSize === 0n || size <= targetSize)) {
      target = m;
      targetSize = size;
    }
  }
  if (target === null && cutting.length > 0) target = cutting[cutting.length - 1];
  if (target !== null) cents.set(memberKey(target), cents.get(memberKey(target))! + potCents - sum);
  const out = new Map<string, string>();
  for (const [id, c] of cents) {
    const neg = c < 0n;
    const a = neg ? -c : c;
    out.set(id, `${neg ? '-' : ''}${a / 100n}.${String(a % 100n).padStart(2, '0')}`);
  }
  return out;
}

/** The sheet as it stood at the end of a period whose to-date is on or before the sheet's today, or,
 *  for a closed or soft-closed period, as it stood when it was closed (its cuts fixed then, live
 *  again once it is reopened): that day as the sheet's today, the pot then ('' when none), the pools and their members then,
 *  and the people with a hold in force that day. */
export interface PeriodPools {
  period: string;
  today: string;
  pot: string;
  pools: Pool[];
  held: number[];
}

/** Each ended, closed or soft-closed period's pools (see PeriodPools), by from-date; read from the store. */
export function fetchPoolHistory(sheet: string): Promise<PeriodPools[]> {
  return getJson<PeriodPools[]>(`${base(sheet)}/history`);
}

/** Each pool's cuts by member key at the end of a period, by pool name (see allPoolCuts): a
 *  member's retirement and holds as they stood that day. */
export function periodPoolCuts(past: PeriodPools): Map<string, Map<string, string> | null> {
  return allPoolCuts(
    past.pools,
    past.pot,
    (m) => m.pool === null && m.retired,
    (m) => m.personId !== null && past.held.includes(m.personId),
    past.today,
  );
}
