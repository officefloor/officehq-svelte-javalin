import { cents, dueCents } from './money';

// A pool: a name and its members, each a person (personId) or another pool (poolId) with a share
// percent; the other id is null. A membership may carry a from-date and a to-date (inclusive; null:
// open on that side).
export type PoolMember = {
  personId: number | null;
  poolId: number | null;
  name: string;
  share: string;
  from?: string | null;
  to?: string | null;
};
// `crew` marks a crew shown as a pool: its members are the crew's lead and members, worked out from
// the crew (see crewPools), and none are added from the pool's row.
export type Pool = { id: number; name: string; members: PoolMember[]; crew?: boolean };

// 100.00 (in hundredths) split equally among `n`, as patrons' shares are: each rounded half to even,
// the remainder to the first.
export function splitShares(n: number): number[] {
  if (n === 0) return [];
  const q = Math.floor(10000 / n);
  const r = 10000 % n;
  const each = 2 * r > n || (2 * r === n && q % 2 === 1) ? q + 1 : q;
  const shares = Array.from({ length: n }, () => each);
  shares[0] += 10000 - each * n;
  return shares;
}

// Every crew as a pool under its name, after the sheet's own pools: the lead then the members in the
// order added, at equal shares (the remainder on the lead, or on the first member of a crew left
// without a lead). Its id is the crew's id negated, so it
// never meets a pool's id.
export function crewPools(
  crews: { id: number; name: string; leadId: number | null; lead: string | null; members: { personId: number; name: string }[] }[],
): Pool[] {
  return crews.map((k) => {
    const people = [...(k.leadId === null ? [] : [{ personId: k.leadId, name: k.lead ?? '' }]), ...k.members];
    const shares = splitShares(people.length);
    return {
      id: -k.id,
      name: k.name,
      crew: true,
      members: people.map((p, i) => ({
        personId: p.personId,
        poolId: null,
        name: p.name,
        share: (shares[i] / 100).toFixed(2),
      })),
    };
  });
}

// A member's key among its pool's members: the person's id, or `pool-<pool name>`.
export function keyOf(m: PoolMember): string {
  return m.poolId !== null ? `pool-${m.name}` : String(m.personId);
}

// A member's share in hundredths of a percent, as given (a retired person's counts in full).
export function shareOf(m: PoolMember, _retired: Set<number>): number {
  return cents(m.share);
}

// Whether a membership's dates include `day` ('' for any day: no dates are checked).
export function inForce(m: PoolMember, day: string): boolean {
  return day === '' || ((!m.from || m.from <= day) && (!m.to || day <= m.to));
}

// The pool with only the members whose dates include `day`: a member out of its dates is left out
// entirely (no share toward the total, no cut).
function current(pool: Pool, day: string): Pool {
  return { ...pool, members: pool.members.filter((m) => inForce(m, day)) };
}

// The pool's total share on `day`: the members in force then, a retired one's share counting as given.
export function totalOf(pool: Pool, retired: Set<number>, day = ''): number {
  return current(pool, day).members.reduce((sum, m) => sum + shareOf(m, retired), 0);
}

// Each member's cut of `potCents` in whole cents, by member key; none (an empty map) when the pool
// is not balanced, there is no pot (null), or every member is a retired person. A retired member and a
// held member (a person with a hold in force on the day the screen is worked out on) are left out of the
// cuts (each cuts 0.00, though their share counts toward the total); the members left with a cut share out
// the whole pot in proportion to their shares: a member's cut is the pot times their share divided by
// the shares of the members with a cut, added up, rounded half to even. The remainder (the pot minus
// the cuts added up) goes to the member with the smallest non-zero cut, the latest added on a tie (a
// member with no cut gets none); when no member's cut is non-zero it goes to the last member with a
// share left in the cuts, so the cuts total the pot. When no member is left with a cut, each cuts 0.00.
function cutsOf(pool: Pool, potCents: number | null, retired: Set<number>, held: Set<number>): Map<string, number> {
  const cuts = new Map<string, number>();
  if (potCents === null || totalOf(pool, retired) !== 10000) return cuts;
  const isRetired = (m: PoolMember): boolean => m.personId !== null && retired.has(m.personId);
  if (pool.members.length > 0 && pool.members.every(isRetired)) return cuts;
  const cutShare = (m: PoolMember): number =>
    m.personId !== null && (held.has(m.personId) || retired.has(m.personId)) ? 0 : shareOf(m, retired);
  const shares = pool.members.reduce((sum, m) => sum + cutShare(m), 0);
  let sum = 0;
  let smallest: PoolMember | null = null;
  let lastWithShare: PoolMember | null = null;
  for (const m of pool.members) {
    const share = cutShare(m);
    const cut = share === 0 ? 0 : proportion(potCents, share, shares);
    cuts.set(keyOf(m), cut);
    sum += cut;
    if (share > 0) lastWithShare = m;
    if (cut !== 0 && (smallest === null || Math.abs(cut) <= Math.abs(cuts.get(keyOf(smallest)) ?? 0))) smallest = m;
  }
  const taker = smallest ?? lastWithShare;
  if (taker !== null) cuts.set(keyOf(taker), (cuts.get(keyOf(taker)) ?? 0) + potCents - sum);
  return cuts;
}

// `amountCents` times `part` divided by `whole` (whole > 0), rounded half to even, in BigInt so it stays exact.
function proportion(amountCents: number, part: number, whole: number): number {
  if (amountCents < 0) return -proportion(-amountCents, part, whole);
  const product = BigInt(amountCents) * BigInt(part);
  const d = BigInt(whole);
  const q = product / d;
  const twice = (product % d) * 2n;
  const up = twice > d || (twice === d && q % 2n === 1n);
  return Number(up ? q + 1n : q);
}

// Every pool's cuts, by pool id; `held` is the people with a hold in force on the screen's day, and
// `day` that day: a member whose dates do not include it is left out (no cut). A pool that is a member of none shares out the sheet's pot ('' for
// none); a pool that is a member of another shares out its cut there (none when the pool above has
// no cuts).
export function poolCuts(
  pools: Pool[],
  retired: Set<number>,
  pot: string,
  held: Set<number> = new Set(),
  day = '',
): Map<number, Map<string, number>> {
  const out = new Map<number, Map<string, number>>();
  const nested = new Set(pools.flatMap((p) => p.members.filter((m) => m.poolId !== null).map((m) => m.poolId)));
  const share = (pool: Pool, potCents: number | null, seen: Set<number>): void => {
    if (seen.has(pool.id)) return; // never loops, even on a bad store
    seen.add(pool.id);
    const inDates = current(pool, day);
    const cuts = cutsOf(inDates, potCents, retired, held);
    out.set(pool.id, cuts);
    for (const m of inDates.members) {
      const child = m.poolId !== null ? pools.find((p) => p.id === m.poolId) : undefined;
      if (child) share(child, cuts.get(keyOf(m)) ?? null, seen);
    }
  };
  const seen = new Set<number>();
  for (const p of pools) if (!nested.has(p.id)) share(p, pot === '' ? null : cents(pot), seen);
  return out;
}

// Each person's cut total in whole cents, by person id: their cuts across every pool they are a
// member of, added up (a pool that shows no cuts adds nothing).
export function personCutTotals(pools: Pool[], cuts: Map<number, Map<string, number>>): Map<number, number> {
  const totals = new Map<number, number>();
  for (const pool of pools) {
    const poolCut = cuts.get(pool.id);
    if (!poolCut) continue;
    for (const m of pool.members) {
      if (m.personId === null) continue;
      const cut = poolCut.get(keyOf(m));
      if (cut !== undefined) totals.set(m.personId, (totals.get(m.personId) ?? 0) + cut);
    }
  }
  return totals;
}

// The ids of the people with a hold in force on `day`: one whose dates (inclusive; an open-ended one
// has no to-date) include it.
export function heldPeople(
  people: { id: number; holds?: { from: string; to: string | null }[] }[],
  day: string,
): Set<number> {
  return new Set(
    people.filter((p) => (p.holds ?? []).some((h) => h.from <= day && (h.to === null || day <= h.to))).map((p) => p.id),
  );
}
