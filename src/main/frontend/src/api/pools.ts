import { getJson, postJson } from './http';

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/pools`;
}

/** A pool's member: a person of the sheet, or another pool of it, with a share percent. */
export interface PoolMember {
  /** The person; null when the member is a pool. */
  personId: number | null;
  /** The member pool; null when the member is a person. */
  poolId: number | null;
  name: string;
  /** Two decimals. */
  share: string;
  /** Whether the person was retired when the pool was read: their share still counts in the
   *  total, but they get no cut (never for a pool). */
  retired: boolean;
  /** Their cut of the pot, two decimals, as read; null when the pool has no cuts. */
  cut: string | null;
  /** Whether a hold of the person was in force on the sheet's today when the pool was read: they
   *  then get no cut, their share spread over the others with a cut (never for a pool). */
  held: boolean;
  /** The membership's from-date and to-date (YYYY-MM-DD, inclusive), null when not given. */
  from: string | null;
  to: string | null;
}

/** Whether a membership's dates include a date: a member outside them is left out of the pool
 *  entirely (not in the total share, not in the balance, no cut). */
export function memberCurrent(m: PoolMember, date: string): boolean {
  return (m.from === null || date >= m.from) && (m.to === null || date <= m.to);
}

/** Whether a member gets a cut, and whether their share counts in the pool's total. */
export interface MemberState {
  /** Retired: their share still counts, but they get no cut (none at all when every member is). */
  retired: (m: PoolMember) => boolean;
  /** On hold on the sheet's today: their share still counts, but they get no cut. */
  held: (m: PoolMember) => boolean;
  /** The sheet's today: a member whose dates do not include it is left out entirely. */
  today: string;
}

export interface Pool {
  id: number;
  name: string;
  /** In the order they were added. */
  members: PoolMember[];
  /** The members' shares summed, a retired member's as given, one whose dates do not include the
   *  sheet's today counting 0.00; two decimals. */
  totalShare: string;
  /** Whether the total is exactly 100.00. */
  balanced: boolean;
  /** The sheet's pot, two decimals, or null for none. */
  pot: string | null;
  /** The pool this one is a member of, or null for none. */
  parentId: number | null;
  /** The crew this pool is (its members are the crew's lead and members at equal shares, the
   *  remainder on the lead; none can be added, and it is a member of no pool), or null for a pool
   *  of the sheet's own. */
  crewId: number | null;
  /** Each member's cut history, by history key (see historyKey) and then period name: for every
   *  closed or soft-closed period, the cut fixed when it was closed; for every other period whose
   *  to-date is on or before the sheet's today, the cut as it stood at the end of that period (in
   *  from-date order); null when there was none. */
  history?: Record<string, Record<string, string | null>> | null;
}

/** A member's key in its pool's cut history: the person's id, or pool:<id> for a pool. */
export function historyKey(m: PoolMember): string {
  return m.poolId !== null ? `pool:${m.poolId}` : String(m.personId);
}

/** A member's cut at the end of each past period, in from-date order: [period name, cut or ''] pairs. */
export function cutHistory(pool: Pool, m: PoolMember): [string, string][] {
  return Object.entries(pool.history?.[historyKey(m)] ?? {}).map(([name, cut]) => [name, cut ?? '']);
}

/** A member's key, unique within its pool: the person's id, or pool-<name> for a pool. */
export function memberKey(m: PoolMember): string {
  return m.poolId !== null ? `pool-${m.name}` : String(m.personId);
}

/** The sheet's pools, in the order they were added. */
export function getPools(sheet: string): Promise<Pool[]> {
  return getJson<Pool[]>(base(sheet));
}

/** Add a pool (name trimmed); answers the pools as they now are. A blank or used name is refused. */
export function addPool(sheet: string, name: string): Promise<Pool[]> {
  return postJson<Pool[]>(base(sheet), { name });
}

/** Add a person, or another pool, to a pool with a share; answers the pools as they now are. A
 *  person already in the pool, a share not more than 0.00 and at most 100.00 with two decimals, a
 *  pool already a member of a pool, one that would contain itself, or a chain of pools more than
 *  three deep, or a to-date before the from-date, is refused. */
export function addPoolMember(
  sheet: string,
  poolId: number,
  member: { personId: number } | { memberPoolId: number },
  share: string,
  from: string | null = null,
  to: string | null = null,
): Promise<Pool[]> {
  return postJson<Pool[]>(`${base(sheet)}/${poolId}/members`, { ...member, share, from, to });
}

/** A share percent as typed: more than 0.00, at most 100.00, with at most two decimals. */
export const SHARE = /^\d{1,3}(\.\d{1,2})?$/;

/** Whether a member's share counts in the pool's total: current on the sheet's today (retired or not). */
function counts(m: PoolMember, state: MemberState): boolean {
  return memberCurrent(m, state.today);
}

/** A pool's total share in hundredths, a member whose dates do not include the sheet's today
 *  counting 0.00 (a retired member's share counts as given). */
export function totalHundredths(members: PoolMember[], state: MemberState): number {
  return members.reduce((sum, m) => sum + (counts(m, state) ? Math.round(Number(m.share) * 100) : 0), 0);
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

/** pot × share / shares in hundredths, rounded half to even (all three are in hundredths; shares > 0). */
function cutOf(pot: bigint, share: bigint, shares: bigint): bigint {
  const n = pot * share;
  const q = n / shares;
  const r = n % shares;
  return r * 2n > shares || (r * 2n === shares && q % 2n === 1n) ? q + 1n : q;
}

/** The members' cuts of the pot, by member key (see memberKey), two decimals. A member with a cut is
 *  neither retired nor on hold (null when every current member is retired); each such member's cut is the pot times their share over the shares
 *  of the members with a cut, added up, rounded half to even (0.00 for the others), the remainder to
 *  the smallest non-zero cut (the latest added on a tie; with none, the last member with a share), so they total the pot; every cut is 0.00 when no
 *  member has one; a member whose dates do not include the sheet's today has none
 *  (no entry). Null when there is no pot or the pool is unbalanced. */
export function cuts(pot: string | null, members: PoolMember[], state: MemberState): Map<string, string> | null {
  if (pot === null || totalHundredths(members, state) !== 10000) return null;
  if (members.filter((m) => counts(m, state)).every((m) => state.retired(m))) return null;
  const p = hundredths(pot);
  const hasCut = (m: PoolMember) => counts(m, state) && !state.retired(m) && !state.held(m);
  const shares = members.reduce((sum, m) => sum + (hasCut(m) ? hundredths(m.share) : 0n), 0n);
  const each = members.map((m) => (hasCut(m) && shares > 0n ? cutOf(p, hundredths(m.share), shares) : 0n));
  // The remainder goes to the smallest non-zero cut (the latest added on a tie); with no non-zero
  // cut, to the last member with a cut and a share (else the last member with a cut).
  let to = -1;
  each.forEach((c, i) => {
    if (hasCut(members[i]) && c > 0n && (to < 0 || c <= each[to])) to = i;
  });
  if (to < 0) {
    members.forEach((m, i) => {
      if (hasCut(m) && hundredths(m.share) > 0n) to = i;
    });
  }
  if (to < 0) {
    members.forEach((m, i) => {
      if (hasCut(m)) to = i;
    });
  }
  if (to >= 0) each[to] += p - each.reduce((a, b) => a + b, 0n);
  // A member left out by their dates has no cut at all.
  return new Map(
    members.filter((m) => memberCurrent(m, state.today)).map((m) => [memberKey(m), money(each[members.indexOf(m)])]),
  );
}

/** Each pool's cuts, by pool id: a pool that is a member of none shares the sheet's pot; one that
 *  is a member of another shares its cut there (none when that pool has no cuts). */
export function allCuts(pools: Pool[], state: MemberState): Map<number, Map<string, string> | null> {
  const byId = new Map(pools.map((p) => [p.id, p]));
  const out = new Map<number, Map<string, string> | null>();
  const of = (p: Pool, seen: Set<number>): Map<string, string> | null => {
    if (out.has(p.id)) return out.get(p.id)!;
    let pot: string | null = p.pot;
    const parent = p.parentId === null ? undefined : byId.get(p.parentId);
    if (parent) {
      pot = seen.has(parent.id) ? null : (of(parent, new Set([...seen, p.id]))?.get(`pool-${p.name}`) ?? null);
    }
    const c = cuts(pot, p.members, state);
    out.set(p.id, c);
    return c;
  };
  pools.forEach((p) => of(p, new Set([p.id])));
  return out;
}

/** Each person's cut total in cents, by person id: their cuts across every pool they are a member
 *  of, added up (a pool with no cuts adds nothing). */
export function personCutTotals(pools: Pool[], state: MemberState): Map<number, number> {
  const out = new Map<number, number>();
  const all = allCuts(pools, state);
  for (const p of pools) {
    const c = all.get(p.id);
    if (!c) continue;
    for (const m of p.members) {
      const cut = m.personId === null ? undefined : c.get(memberKey(m));
      if (m.personId === null || cut === undefined) continue;
      out.set(m.personId, (out.get(m.personId) ?? 0) + Number(hundredths(cut)));
    }
  }
  return out;
}
