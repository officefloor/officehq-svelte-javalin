// The pools of the active sheet, in the order they were added. Shared reactive state.
import { getJson, postJson } from './api/http';
import { session } from './session.svelte';
import { people } from './people.svelte';
import { hundredths, showHundredths } from './rates.svelte';
import { trimmedSum } from './totals.svelte';

/** A pool member: a person of the sheet (`personId`) or another pool (`pool`, its name), and their
 *  share percent (two decimals). A retired member (a person with a retirement date set, whatever the
 *  date) still counts their share toward the pool's total but has no cut (0.00), their share spread over
 *  the others like a held member's; a pool whose every member is retired shows no cuts (null). `cut` is their two-decimal cut of the pool's pot, as the
 *  store works it out; null in an unbalanced pool or when the pool has no pot. A pool that is a
 *  member of none shares out the sheet's pot; one that is a member of another shares out its cut there. */
export type PoolMember = {
  personId: number | null;
  pool: string | null;
  name: string;
  share: string;
  /** The membership's from- and to-dates (yyyy-mm-dd), null when not given. */
  from: string | null;
  to: string | null;
  /** Whether the membership's dates include the sheet's today: an inactive member is left out of the
   *  pool's total and has no cut. */
  active: boolean;
  retired: boolean;
  /** A person with a hold in force on the sheet's today: no cut, their share spread over the others. */
  held: boolean;
  cut: string | null;
  /** For every period whose to-date is on or before the sheet's today (by from-date): the member's
   *  cut as it stood at the end of that period, null when there was none. A closed or soft-closed
   *  period (whatever its to-date) is listed too, with the cut fixed at the moment it was closed. */
  cutHistory?: { period: string; cut: string | null }[];
};

/** A pool member's key, as it shows in its `data-testid`: the person's id, or `pool-<name>`. */
export function memberKey(m: PoolMember): string {
  return m.pool !== null ? `pool-${m.pool}` : String(m.personId);
}

/** A pool: `totalShare` is its members' shares added up (inactive members' left out), and it is
 *  `balanced` when that total is exactly 100.00. A crew is also a pool (`crew` true), under its name:
 *  its lead and members at equal shares of 100.00 (the remainder on the lead), worked out by the store;
 *  it takes no members here and is a member of no pool. */
export type Pool = { name: string; crew: boolean; totalShare: string; balanced: boolean; members: PoolMember[] };

/** A share percent as typed: digits with up to two decimals. */
export const SHARE = /^\d{1,3}(\.\d{1,2})?$/;

export const pools = $state({ sheet: '', list: [] as Pool[] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/pools`;
}

/** Re-read the pools of `sheet` from the store. A reply for a sheet no longer active is dropped. */
export async function loadPools(sheet: string): Promise<void> {
  if (pools.sheet !== sheet) {
    pools.sheet = sheet;
    pools.list = [];
  }
  if (!sheet) return;
  const list = await getJson<Pool[]>(base(sheet));
  if (session.sheet === sheet) pools.list = list;
}

/** Adds a pool; the store refuses a blank or repeated name. */
export async function addPool(name: string): Promise<void> {
  const sheet = session.sheet;
  const p = await postJson<Pool>(base(sheet), { name }, session.user);
  if (session.sheet === sheet && !pools.list.some((x) => x.name === p.name)) pools.list.push(p);
}

/** Adds a person (`{ personId }`) or another pool (`{ memberPool }`) to a pool with a share and optional
 *  from- and to-dates (blank: none); the store refuses a member already in it, a bad share, a to-date
 *  before the from-date, and a pool nested against the rules. */
export async function addPoolMember(
  pool: string,
  member: { personId: number } | { memberPool: string },
  share: string,
  from = '',
  to = '',
): Promise<void> {
  const sheet = session.sheet;
  await postJson<void>(`${base(sheet)}/members`, { pool, ...member, share, from, to }, session.user);
  await loadPools(sheet);
}

/** A person's cut total in hundredths: their cuts across every pool they are a member of, added up;
 *  a pool that shows no cut for them adds nothing. */
export function personCutCents(personId: number): bigint {
  let cents = 0n;
  for (const p of pools.list) {
    for (const m of p.members) {
      if (m.personId === personId && m.cut !== null) cents += hundredths(m.cut);
    }
  }
  return cents;
}

/** The sheet's cut total: everyone's cut total (see personCutCents) added up, trimmed (see trimmedSum). */
export function sheetCutTotal(): string {
  return showHundredths(trimmedSum(people.list.map((p) => personCutCents(p.id))));
}
