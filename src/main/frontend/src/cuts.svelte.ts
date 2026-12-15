// Each pool member's cut of the pot, and each person's cut total across every pool they are a member of.
// A pool in no pool takes the sheet's pot; a pool that is a member of another takes its cut there as its pot.
import { pools, type Pool, type PoolMember } from './pools.svelte';
import { people } from './people.svelte';
import { settings } from './settings.svelte';
import { session } from './session.svelte';
import { inHold } from './claims.svelte';

/** Whether a member is retired: as the people list holds them now, else as the pool was read. A pool never is. */
export function retired(m: PoolMember): boolean {
  if (m.personId === null) return false;
  const p = people.list.find((x) => x.id === m.personId);
  return p ? p.retiredFrom !== null : m.retired;
}

/** Whether a member has a hold in force on the sheet's today (a hold whose dates include it). A pool never has. */
export function held(m: PoolMember): boolean {
  if (m.personId === null || session.today === null) return false;
  const p = people.list.find((x) => x.id === m.personId);
  return p ? inHold(p.holds, session.today) : false;
}

/** Whether a membership's dates include the sheet's today; a member whose dates do not is left out entirely. */
export function inForce(m: PoolMember): boolean {
  const today = session.today;
  if (today === null) return true;
  return (m.from === null || m.from <= today) && (m.to === null || m.to >= today);
}

/** Whether a member has no cut: retired, or with a hold in force today. */
function noCut(m: PoolMember): boolean {
  return retired(m) || held(m);
}

/** The pool's total share in cents, a retired member's share counting as given; a member not in force today is left out. */
export function totalCents(pool: Pool): number {
  return pool.members.reduce((t, m) => t + (!inForce(m) ? 0 : Math.round(Number(m.share) * 100)), 0);
}

/** An amount of two decimals as text in cents. */
function cents(text: string): bigint {
  const [whole, frac = ''] = text.trim().split('.');
  return BigInt(whole || '0') * 100n + BigInt((frac + '00').slice(0, 2));
}

/** Cents as an amount of two decimals. */
export function money(c: bigint): string {
  const neg = c < 0n;
  const a = neg ? -c : c;
  return `${neg ? '-' : ''}${a / 100n}.${String(a % 100n).padStart(2, '0')}`;
}

/** A member's key among its pool's members: the person's id, or pool:<name> for a member pool. */
export function key(m: PoolMember): string {
  return m.personId !== null ? String(m.personId) : `pool:${m.pool}`;
}

/**
 * Each member's cut of `potText` in cents (by member key), when the pool is balanced and has a pot: the pot
 * times their share divided by the shares of the members with a cut added up, rounded half to even to the
 * cent; a retired member, or one with a hold in force on the sheet's today, is left out (cuts 0.00) and their
 * share spread over the others in proportion to theirs. What the cuts leave of the pot goes to the member with the
 * smallest non-zero cut (the latest added on a tie), or, when no cut is non-zero, to the last member with a cut
 * and a share, so the cuts add up to exactly the pot. When every
 * member is retired there are no cuts; when no member is left with a cut otherwise, each cuts 0.00. Otherwise no
 * member has a cut.
 */
function cuts(pool: Pool, potText: string | null): Map<string, bigint> {
  const each = new Map<string, bigint>();
  if (potText === null || totalCents(pool) !== 10000) return each;
  const pot = cents(potText);
  let total = 0n;
  const members = pool.members.filter(inForce); // a member whose dates do not include today has no cut at all
  if (members.every(retired)) return each; // a pool whose every member is retired shows no cuts
  for (const m of members) if (!noCut(m)) total += cents(m.share);
  let sum = 0n;
  let smallest: PoolMember | null = null; // the member with the smallest non-zero cut, the latest added on a tie
  let lastShared: PoolMember | null = null; // the last member with a cut and a share
  for (const m of members) {
    if (noCut(m) || total === 0n) {
      each.set(key(m), 0n);
      continue;
    }
    const share = cents(m.share);
    const n = pot * share;
    let q = n / total;
    const twice = (n % total) * 2n;
    if (twice > total || (twice === total && q % 2n === 1n)) q += 1n;
    each.set(key(m), q);
    sum += q;
    if (share !== 0n) lastShared = m;
    if (q !== 0n && (smallest === null || q <= each.get(key(smallest))!)) smallest = m;
  }
  const taker = smallest ?? lastShared;
  if (taker !== null) each.set(key(taker), each.get(key(taker))! + pot - sum);
  return each;
}

/** Each pool's member cuts in cents (by pool name, then member key). */
const allCuts = $derived.by(() => {
  const byName = new Map(pools.list.map((p) => [p.name, p]));
  const parent = new Map<string, string>();
  for (const p of pools.list) for (const m of p.members) if (m.pool !== null) parent.set(m.pool, p.name);
  const out = new Map<string, Map<string, bigint>>();
  const resolve = (name: string, seen: Set<string>): Map<string, bigint> => {
    const done = out.get(name);
    if (done) return done;
    const pool = byName.get(name)!;
    let pot: string | null = null;
    const above = parent.get(name);
    if (above === undefined || !byName.has(above)) pot = settings.pot;
    else if (!seen.has(above)) {
      const c = resolve(above, new Set([...seen, name])).get(`pool:${name}`);
      pot = c === undefined ? null : money(c);
    }
    const c = cuts(pool, pot);
    out.set(name, c);
    return c;
  };
  for (const p of pools.list) resolve(p.name, new Set([p.name]));
  return out;
});

/** Each person's cut total in cents (by person id): their cuts across every pool they are a member of. */
const personTotals = $derived.by(() => {
  const out = new Map<number, bigint>();
  for (const p of pools.list) {
    const c = allCuts.get(p.name);
    if (!c) continue;
    for (const m of p.members) {
      if (m.personId === null) continue;
      const v = c.get(key(m));
      if (v !== undefined) out.set(m.personId, (out.get(m.personId) ?? 0n) + v);
    }
  }
  return out;
});

/** The member cuts of the pool named `name`, as amounts of two decimals (by member key). */
export function poolCutsOf(name: string): Map<string, string> {
  const out = new Map<string, string>();
  for (const [k, v] of allCuts.get(name) ?? []) out.set(k, money(v));
  return out;
}

/** A person's cut total in cents: 0 when no pool shows them a cut. */
export function personCutCents(personId: number): bigint {
  return personTotals.get(personId) ?? 0n;
}

/** The sheet's cut total in cents: everyone's cut totals added up. */
export function sheetCutCents(): bigint {
  let t = 0n;
  for (const v of personTotals.values()) t += v;
  return t;
}
