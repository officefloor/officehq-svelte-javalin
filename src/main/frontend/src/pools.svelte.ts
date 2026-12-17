// The active sheet's pools: each has a unique name and members, people of the sheet or other pools,
// each with a share percent. A pool is balanced when its members' shares total exactly 100.00, a
// retired member's share counting as given. Each member of a balanced pool is shown a cut of the
// pool's pot: the sheet's pot for a pool that is a member of none, otherwise its cut in the pool
// above. A pool is a member of at most one pool, never contains itself, and a chain of pools is at
// most three deep. A crew is also a pool (see {@link crewPool}), listed after the pools; a pool and
// a crew never share a name. For every period that has ended, each member is also shown their cut
// as it stood at the end of that period (see {@link cutsAt}); for a closed or soft-closed period, the
// cut fixed at closing instead (see {@link cutsFor}).
import { getJson, postJson } from './api/http';
import { crews, personName, type Crew } from './crews.svelte';
import { people, retired, covers } from './people.svelte';
import { session } from './session.svelte';
import { settings } from './settings.svelte';
import type { Period } from './periods.svelte';

/** A member: a person (personId) or another pool (poolId), the other null; its from- and to-date
 *  (inclusive, YYYY-MM-DD) are null when not given. */
export type PoolMember = {
  personId: number | null;
  poolId: number | null;
  name: string;
  share: string;
  from: string | null;
  to: string | null;
  /** The sheet's today the member was added on; null (or absent) when not recorded: always there. */
  addedOn?: string | null;
};

/** What a cut is worked out from: the pools (with their members), the day taken as the sheet's
 *  today, and the sheet's pot ('' for none). */
/** `recordedBy`: for a past day, the day whose end the cuts stand at — only the retirements
 *  recorded by then count; absent for the sheet as it stands now. */
type CutView = { pools: Pool[]; today: string | null; pot: string; recordedBy?: string };

/** The view as the sheet stands now. */
function currentView(): CutView {
  return { pools: allPools(), today: session.today, pot: settings.pot };
}

/** Whether the membership's dates include the sheet's today; a member whose dates do not is left
 *  out entirely: not in the total share, not in the balance, no cut. */
export function inForce(m: PoolMember): boolean {
  return inForceOn(m, session.today);
}

/** Whether the membership's dates include the day (null: always). */
function inForceOn(m: PoolMember, today: string | null): boolean {
  if (today === null) return true;
  return (m.from === null || m.from <= today) && (m.to === null || today <= m.to);
}

/** What the member select chooses: a person or a pool, by id. */
export type MemberChoice = { kind: 'person' | 'pool'; id: number };

/** The member's key, unique within its pool: the person's id, or pool-<name> for a pool. */
export function memberKey(m: PoolMember): string {
  return m.poolId !== null ? `pool-${m.name}` : String(m.personId);
}

const MAX_DEPTH = 3;
/** A pool; crewId is set on the pool a crew is (its id then is the crew's id negated). */
export type Pool = { id: number; name: string; members: PoolMember[]; crewId?: number;
  /** The sheet's today the pool was added on; null (or absent) when not recorded: always there. */
  addedOn?: string | null };

export const pools = $state<{ list: Pool[] }>({ list: [] });

/** The pool a crew is: under the crew's name, the lead and the members as its members (in that
 *  order) at equal shares, 100.00 split as patrons' shares are: each rounded half to even to two
 *  decimals, the remainder on the lead. */
export function crewPool(crew: Crew): Pool {
  return crewPoolOn(crew, null);
}

/** Whether a thing added on `addedOn` (null or absent: not recorded) was there on the day (null: now). */
function addedBy(addedOn: string | null | undefined, day: string | null): boolean {
  return day === null || addedOn === null || addedOn === undefined || addedOn <= day;
}

/** The pool a crew was at the end of the day (null: now): only the members added by then. */
function crewPoolOn(crew: Crew, day: string | null): Pool {
  const kept = crew.members.filter((m) => addedBy(m.addedOn, day));
  // A crew with no lead (it left the sheet) is its members alone, the remainder on the first.
  const ids = [...(crew.leadId === null ? [] : [{ personId: crew.leadId, name: crew.lead }]), ...kept];
  if (ids.length === 0) return { id: -crew.id, crewId: crew.id, name: crew.name, members: [], addedOn: crew.addedOn };
  const each = Number(divHalfEven(10000n, BigInt(ids.length)));
  const shares = ids.map(() => each);
  shares[0] += 10000 - each * ids.length;
  return {
    id: -crew.id,
    crewId: crew.id,
    name: crew.name,
    addedOn: crew.addedOn,
    members: ids.map((m, i) => ({
      personId: m.personId,
      poolId: null,
      name: personName(m.personId, m.name),
      share: formatCents(shares[i]),
      from: null,
      to: null
    }))
  };
}

/** Every pool of the sheet: the pools in the order added, then the crews' pools in the order added. */
export function allPools(): Pool[] {
  return [...pools.list, ...crews.list.map(crewPool)];
}

/** Every pool of the sheet as it stood at the end of the day: those added by then, each with the
 *  members added by then. */
function allPoolsOn(day: string): Pool[] {
  const kept = (p: Pool): Pool => ({ ...p, members: p.members.filter((m) => addedBy(m.addedOn, day)) });
  return [
    ...pools.list.filter((p) => addedBy(p.addedOn, day)).map(kept),
    ...crews.list.filter((c) => addedBy(c.addedOn, day)).map((c) => crewPoolOn(c, day))
  ];
}

/** The pot as it stood on the day: the value recorded with the latest from-date on or before it;
 *  '' when none (or blank). */
function potOn(day: string): string {
  let best: { from: string; value: string } | undefined;
  for (const d of (settings.history as Record<string, { from: string; value: string }[] | undefined>)['pot'] ?? []) {
    if (d.from <= day && (best === undefined || d.from > best.from)) best = d;
  }
  return best?.value ?? '';
}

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
  if (crews.list.some((c) => c.name === value)) throw new Error(`There is already a crew named ${value}.`);
  pools.list = await postJson<Pool[]>(base(sheet), { name: value });
}

/** Add a person or another pool to a pool with a share percent (more than 0.00, at most 100.00,
 *  two decimals) and an optional from- and to-date (a to-date before the from-date is refused). A pool already a member of a pool, one that would contain itself, or one making
 *  a chain of pools more than three deep, is refused. */
export async function addPoolMember(
  sheet: string,
  pool: Pool,
  choice: MemberChoice | null,
  share: string,
  fromDate = '',
  toDate = ''
): Promise<void> {
  if (choice === null) throw new Error('Choose the person or pool to add.');
  const value = share.trim();
  if (!/^\d{1,3}(\.\d{1,2})?$/.test(value)) throw new Error('Enter the share as a percent with up to two decimals.');
  const cents = toCents(value);
  if (cents <= 0 || cents > 10000) throw new Error('The share must be more than 0.00 and at most 100.00.');
  const from = fromDate.trim();
  const to = toDate.trim();
  const isDate = /^\d{4}-\d{2}-\d{2}$/;
  if (from !== '' && !isDate.test(from)) throw new Error("Enter the membership's from-date as YYYY-MM-DD.");
  if (to !== '' && !isDate.test(to)) throw new Error("Enter the membership's to-date as YYYY-MM-DD.");
  if (from !== '' && to !== '' && to < from) throw new Error('The to-date cannot be before the from-date.');
  const dates = { from, to };
  if (choice.kind === 'person') {
    if (pool.members.some((m) => m.personId === choice.id)) throw new Error('That person is already in the pool.');
    pools.list = await postJson<Pool[]>(`${base(sheet)}/${pool.id}/members`, { personId: choice.id, share: value, ...dates });
    return;
  }
  checkNesting(pool, choice.id);
  pools.list = await postJson<Pool[]>(`${base(sheet)}/${pool.id}/members`, { poolId: choice.id, share: value, ...dates });
}

/** The pool that has pool `id` as a member, if any. */
function parentOf(id: number, list: Pool[] = allPools()): Pool | undefined {
  return list.find((p) => p.members.some((m) => m.poolId === id));
}

/** How many pools deep the chain below pool `id` goes, the pool itself counting one. */
function height(id: number): number {
  const pool = pools.list.find((p) => p.id === id);
  const below = (pool?.members ?? []).filter((m) => m.poolId !== null).map((m) => height(m.poolId as number));
  return 1 + Math.max(0, ...below);
}

function checkNesting(pool: Pool, memberId: number): void {
  const member = pools.list.find((p) => p.id === memberId);
  if (member === undefined) throw new Error('Choose the person or pool to add.');
  if (memberId === pool.id) throw new Error('A pool cannot be a member of itself.');
  if (parentOf(memberId) !== undefined) throw new Error(`The pool ${member.name} is already a member of a pool.`);
  let above = 0;
  for (let p: Pool | undefined = pool; p !== undefined; p = parentOf(p.id)) {
    if (p.id === memberId) throw new Error(`The pool ${pool.name} is within ${member.name}: a pool cannot contain itself.`);
    above++;
  }
  if (above + height(memberId) > MAX_DEPTH) throw new Error(`A chain of pools is at most ${MAX_DEPTH} deep.`);
}

function toCents(value: string): number {
  const [whole, frac = ''] = value.split('.');
  return Number(whole) * 100 + Number(frac.padEnd(2, '0'));
}

/** The member's share, in hundredths of a percent. */
function shareCents(m: PoolMember): number {
  return toCents(m.share);
}

/** Whether the member is a retired person; with `day`, only a retirement recorded by that day counts. */
function isRetired(m: PoolMember, day?: string): boolean {
  if (m.personId === null) return false;
  const person = people.list.find((p) => p.id === m.personId);
  if (person === undefined || !retired(person)) return false;
  return day === undefined || person.retiredOn == null || person.retiredOn <= day;
}

/** Whether the member is a person with a hold in force on the sheet's today. */
function onHoldToday(m: PoolMember, today: string | null): boolean {
  if (m.personId === null || today === null) return false;
  const person = people.list.find((p) => p.id === m.personId);
  return person !== undefined && person.holds.some((h) => covers(h, today));
}

/** The pool's total share, in cents: a retired member's share counts as given, and a member whose
 *  dates do not include the sheet's today is left out. */
export function totalCents(pool: Pool): number {
  return totalCentsOn(pool, session.today);
}

function totalCentsOn(pool: Pool, today: string | null): number {
  return pool.members.filter((m) => inForceOn(m, today)).reduce((sum, m) => sum + shareCents(m), 0);
}

/** n / d rounded half to even (n at least 0, d more than 0). */
function divHalfEven(n: bigint, d: bigint): bigint {
  const q = n / d;
  const twice = (n % d) * 2n;
  return twice > d || (twice === d && q % 2n === 1n) ? q + 1n : q;
}

/** The pool's pot in cents: the sheet's pot for a pool that is a member of none, otherwise its cut
 *  in the pool above; null when there is none (no sheet pot, or an unbalanced pool above). */
function potCents(pool: Pool, view: CutView, depth = 0): bigint | null {
  const parent = parentOf(pool.id, view.pools);
  if (parent === undefined || depth > MAX_DEPTH) {
    const pot = view.pot.trim();
    return parent === undefined && pot !== '' ? BigInt(toCents(pot)) : null;
  }
  return cutCents(parent, view, depth + 1)?.get(`pool-${pool.name}`) ?? null;
}

/** Each member's cut of the pool's pot in cents, by member key; null when not balanced or no pot. */
function cutCents(pool: Pool, view: CutView = currentView(), depth = 0): Map<string, bigint> | null {
  if (totalCentsOn(pool, view.today) !== 10000) return null;
  const pot = potCents(pool, view, depth);
  if (pot === null) return null;
  const out = new Map<string, bigint>();
  // A member whose dates do not include today is left out (no cut at all); a retired member or one
  // on hold today gets a cut of 0.00, their share spread over the others in proportion to theirs;
  // the others split the pot by their shares. A pool whose every member is retired shows no cuts.
  const members = pool.members.filter((m) => inForceOn(m, view.today));
  const retiredThen = (m: PoolMember) => isRetired(m, view.recordedBy);
  if (members.length > 0 && members.every(retiredThen)) return null;
  const withCut = members.filter((m) => !onHoldToday(m, view.today) && !retiredThen(m));
  const divisor = BigInt(withCut.reduce((sum, m) => sum + shareCents(m), 0));
  for (const m of members) out.set(memberKey(m), 0n);
  if (divisor === 0n) return out;
  let rest = pot;
  // The remainder goes to the member with the smallest non-zero cut, the latest added on a tie; when
  // no cut is non-zero, to the last member with a share.
  let smallest: PoolMember | undefined;
  let lastWithShare: PoolMember | undefined;
  for (const m of withCut) {
    const share = shareCents(m);
    const cut = divHalfEven(pot * BigInt(share), divisor);
    out.set(memberKey(m), cut);
    rest -= cut;
    if (share > 0) lastWithShare = m;
    if (cut > 0n && (smallest === undefined || cut <= (out.get(memberKey(smallest)) ?? 0n))) smallest = m;
  }
  const taker = smallest ?? lastWithShare;
  if (taker !== undefined) out.set(memberKey(taker), (out.get(memberKey(taker)) ?? 0n) + rest);
  return out;
}

/** Each member's cut of the pool's pot (two decimals), by member key ({@link memberKey}); null when
 *  the pool is not balanced, has no pot, or its every member is retired. A member's cut is the pot times their share divided by
 *  the shares of the members with a cut added up, rounded half to even to two decimals (a retired
 *  member's is 0.00, as is that of a person with a hold in force on the sheet's today); the pot less
 *  the cuts added up goes to the member with the smallest non-zero cut, the latest added on a tie
 *  (or, when no cut is non-zero, to the last member with a share), so the cuts total the pot (every cut is 0.00 when no member is left with a cut). */
export function cuts(pool: Pool): Map<string, string> | null {
  const out = cutCents(pool);
  return out === null ? null : new Map([...out].map(([k, c]) => [k, formatBig(c)]));
}

/** Each member's cut (two decimals, by member key) as it stood at the end of the day: the pool,
 *  its members, the pot and the holds as they were then, with that day as the sheet's today; null
 *  when the pool was not there then or showed no cuts. */
export function cutsAt(pool: Pool, day: string): Map<string, string> | null {
  const view: CutView = { pools: allPoolsOn(day), today: day, pot: potOn(day), recordedBy: day };
  const then = view.pools.find((p) => p.id === pool.id);
  const out = then === undefined ? null : cutCents(then, view);
  return out === null ? null : new Map([...out].map(([k, c]) => [k, formatBig(c)]));
}

/** Each member's cut (two decimals, by member key) for the period: when it is closed (or
 *  soft-closed), the figures fixed at closing (null when the pool showed no cuts then); otherwise
 *  as it stood at the end of its last day ({@link cutsAt}). */
export function cutsFor(pool: Pool, period: Period): Map<string, string> | null {
  if (period.closed) {
    const fixed = period.poolCuts?.[String(pool.id)];
    return fixed === undefined ? null : new Map(Object.entries(fixed));
  }
  return cutsAt(pool, period.to);
}

function formatBig(cents: bigint): string {
  const sign = cents < 0n ? '-' : '';
  const abs = cents < 0n ? -cents : cents;
  return `${sign}${abs / 100n}.${String(abs % 100n).padStart(2, '0')}`;
}

export function formatCents(cents: number): string {
  return `${Math.floor(cents / 100)}.${String(cents % 100).padStart(2, '0')}`;
}

/** The person's cut total in cents: their cuts across every pool they are a member of, added up;
 *  a pool that shows no cuts (not balanced, or no pot) adds nothing. */
export function personCutCents(personId: number): bigint {
  let sum = 0n;
  for (const pool of allPools()) {
    if (!pool.members.some((m) => m.personId === personId)) continue;
    sum += cutCents(pool)?.get(String(personId)) ?? 0n;
  }
  return sum;
}

/** The person's cut total, two decimals. */
export function personCutTotal(personId: number): string {
  return formatBig(personCutCents(personId));
}

/** The sheet's cut total, two decimals: everyone's cut total added up, trimmed. */
export function sheetCutTotal(ids: number[]): string {
  return trimmedCutTotal(ids.map(personCutCents));
}

/** Cut totals in cents (one per person) added up, two decimals, trimmed: with three or more, the
 *  single highest and the single lowest are left out. */
export function trimmedCutTotal(figures: bigint[]): string {
  let sum = figures.reduce((a, b) => a + b, 0n);
  if (figures.length >= 3) {
    sum -= figures.reduce((a, b) => (b > a ? b : a));
    sum -= figures.reduce((a, b) => (b < a ? b : a));
  }
  return formatBig(sum);
}
