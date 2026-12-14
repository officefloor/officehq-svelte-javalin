// The active sheet's pools, in the order added, each with its members (a person or another pool,
// and a share percent). Re-read whenever a sheet is loaded.
import { getJson, postJson } from './api/http';
import { people, heldOn } from './people.svelte';
import { session } from './session.svelte';
import { current } from './settings.svelte';

export type PoolMember = {
  personId: number | null;
  memberPool: string | null;
  name: string;
  share: string;
  retired: boolean;
  /** The membership's from- and to-dates (yyyy-mm-dd, inclusive), or null for none. */
  from: string | null;
  to: string | null;
};

/** Whether a membership's dates include the sheet's today (no dates: always). */
export function inForce(m: PoolMember): boolean {
  const today = session.today;
  if (today === null) return true;
  return (m.from === null || m.from <= today) && (m.to === null || today <= m.to);
}

/** A member's key within its pool: the person id, or pool-<name> for a pool. */
export function memberKey(m: PoolMember): string {
  return m.memberPool !== null ? `pool-${m.memberPool}` : String(m.personId);
}

/** The pool a pool is a member of, or undefined when it is a member of none. */
export function parentPool(name: string): Pool | undefined {
  return pools.list.find((p) => p.members.some((m) => m.memberPool === name));
}
/** A pool; crew is set for a crew's own pool, listed after the sheet's own pools, whose members are the
 *  crew's lead and members at equal shares (kept by the crew: none are added to it here). */
export type Pool = { name: string; members: PoolMember[]; totalShare: string; balanced: boolean; crew: boolean };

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
  if (m.memberPool !== null) return false;
  const p = people.list.find((x) => x.id === m.personId);
  return p ? p.retiredFrom !== null : m.retired;
}

/** A pool's total share, a retired member's share counting as given and a member whose dates do not
 *  include the sheet's today left out; balanced at exactly 100.00. */
export function poolTotal(pool: Pool): { total: string; balanced: boolean } {
  const cents = pool.members
    .filter(inForce)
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

/** Whether a member is a person with a hold in force on the sheet's today (a pool is never held). */
function heldToday(m: PoolMember): boolean {
  if (m.memberPool !== null || session.today === null) return false;
  const p = people.list.find((x) => x.id === m.personId);
  return p !== undefined && heldOn(p, session.today);
}

/** Each member's cut of the pool's pot, by member key (memberKey). A retired member is left out of the
 *  cuts, as is a person with a hold in force on the sheet's today: each shows 0.00, their share spread
 *  over the others in proportion to theirs; every other member (one with a cut) gets the pot
 *  times their share divided by the shares of the members with a cut added up, rounded half to even
 *  to two decimals, the remainder going to the member with the smallest non-zero cut (the latest
 *  added on a tie; a member whose cut rounds to 0.00 gets none of it, and with no non-zero cut at
 *  all it goes to the last added member with a share) so the cuts total exactly the pot. With no member left with a cut, each shows 0.00 — but a pool whose every
 *  member is retired shows no cuts at all.
 *  A pool that is a member of none has the sheet's pot; one that is a member of another has its cut
 *  in that pool as its pot. A member whose dates do not include the sheet's today is left out
 *  entirely: no cut shown at all. Empty for an unbalanced pool, or with no pot. */
export function poolCuts(pool: Pool, depth = 0): Map<string, string> {
  const out = new Map<string, string>();
  const parent = depth < 10 ? parentPool(pool.name) : undefined;
  const pot = parent ? poolCuts(parent, depth + 1).get(`pool-${pool.name}`) : current('pot');
  if (pot === null || pot === undefined || !poolTotal(pool).balanced) return out;
  const potCents = cents(pot);
  const raw = new Map<string, bigint>();
  const present = pool.members.filter(inForce);
  if (present.length > 0 && present.every(retired)) return out;
  const cutting = present.filter((m) => !retired(m) && !heldToday(m));
  for (const m of present) raw.set(memberKey(m), 0n);
  const shares = cutting.reduce((sum, m) => sum + cents(m.share), 0n);
  let sum = 0n;
  let smallest: PoolMember | null = null;
  let lastShared: PoolMember | null = null;
  for (const m of cutting) {
    const share = cents(m.share);
    const n = potCents * share;
    let q = n / shares;
    const r = n % shares;
    if (r * 2n > shares || (r * 2n === shares && q % 2n === 1n)) q += 1n;
    raw.set(memberKey(m), q);
    sum += q;
    if (share > 0n) lastShared = m;
    if (q !== 0n && (smallest === null || q <= raw.get(memberKey(smallest))!)) smallest = m;
  }
  const top = smallest ?? lastShared ?? cutting[cutting.length - 1] ?? null;
  if (top !== null) raw.set(memberKey(top), raw.get(memberKey(top))! + (potCents - sum));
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

/** Adds a person, or another pool, to a pool with a share and optional from- and to-dates (blank:
 *  none); a to-date before the from-date, a person already in it, a bad share, a
 *  pool already in one, one that would contain itself, or a chain over three deep is refused. */
export async function addPoolMember(
  sheet: string,
  pool: string,
  member: { personId: number } | { memberPool: string },
  share: string,
  from = '',
  to = '',
): Promise<void> {
  replace(sheet, await postJson<Pool>(`${base(sheet)}/pool-members`, { pool, ...member, share, from, to }));
}

/** A person's cut total: their cuts across every pool they are a member of, added up (a pool that
 *  shows no cuts adds nothing), in cents. */
export function personCutCents(personId: number): bigint {
  let sum = 0n;
  for (const pool of pools.list) {
    if (!pool.members.some((m) => m.memberPool === null && m.personId === personId)) continue;
    const cut = poolCuts(pool).get(String(personId));
    if (cut !== undefined) sum += cents(cut);
  }
  return sum;
}

/** A person's cut total as shown, two decimals. */
export function personCutTotal(personId: number): string {
  return money(personCutCents(personId));
}

/** The sheet's cut total: every person's cut total added up. */
export function sheetCutTotal(): string {
  return money(people.list.reduce((sum, p) => sum + personCutCents(p.id), 0n));
}
