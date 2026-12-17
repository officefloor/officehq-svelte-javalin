import { cents, dueCents } from './money';

// A pool: a name and its members, each a person (personId) or another pool (poolId) with a share
// percent; the other id is null.
export type PoolMember = { personId: number | null; poolId: number | null; name: string; share: string };
export type Pool = { id: number; name: string; members: PoolMember[] };

// A member's key among its pool's members: the person's id, or `pool-<pool name>`.
export function keyOf(m: PoolMember): string {
  return m.poolId !== null ? `pool-${m.name}` : String(m.personId);
}

// A member's share in hundredths of a percent; a retired person's counts as 0.
export function shareOf(m: PoolMember, retired: Set<number>): number {
  return m.personId !== null && retired.has(m.personId) ? 0 : cents(m.share);
}

export function totalOf(pool: Pool, retired: Set<number>): number {
  return pool.members.reduce((sum, m) => sum + shareOf(m, retired), 0);
}

// Each member's cut of `potCents` in whole cents, by member key; none (an empty map) when the pool
// is not balanced or there is no pot (null). A member's cut is the pot times their share divided by
// 100, rounded half to even; a retired member cuts 0.00. The remainder (the pot minus the cuts added
// up) goes to the member with the largest share, the earliest added on a tie, so the cuts total the pot.
function cutsOf(pool: Pool, potCents: number | null, retired: Set<number>): Map<string, number> {
  const cuts = new Map<string, number>();
  if (potCents === null || totalOf(pool, retired) !== 10000) return cuts;
  let sum = 0;
  let largest: PoolMember | null = null;
  for (const m of pool.members) {
    const share = shareOf(m, retired);
    const cut = share === 0 ? 0 : dueCents(potCents, m.share);
    cuts.set(keyOf(m), cut);
    sum += cut;
    if (largest === null || share > shareOf(largest, retired)) largest = m;
  }
  if (largest !== null) cuts.set(keyOf(largest), (cuts.get(keyOf(largest)) ?? 0) + potCents - sum);
  return cuts;
}

// Every pool's cuts, by pool id. A pool that is a member of none shares out the sheet's pot ('' for
// none); a pool that is a member of another shares out its cut there (none when the pool above has
// no cuts).
export function poolCuts(pools: Pool[], retired: Set<number>, pot: string): Map<number, Map<string, number>> {
  const out = new Map<number, Map<string, number>>();
  const nested = new Set(pools.flatMap((p) => p.members.filter((m) => m.poolId !== null).map((m) => m.poolId)));
  const share = (pool: Pool, potCents: number | null, seen: Set<number>): void => {
    if (seen.has(pool.id)) return; // never loops, even on a bad store
    seen.add(pool.id);
    const cuts = cutsOf(pool, potCents, retired);
    out.set(pool.id, cuts);
    for (const m of pool.members) {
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
