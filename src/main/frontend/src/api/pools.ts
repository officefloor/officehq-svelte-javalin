import { getJson, postJson } from './http';

/** A member of a pool: the person (or, for a pool that is a member, null and that pool's id), the
 *  name, the share (two decimals), whether retired, and the cut of the pool's pot (two decimals;
 *  blank when the pool is unbalanced, it has no pot, or the member is not current), the
 *  membership's from- and to-date (null when not given), and whether those dates include the
 *  sheet's today (a member that is not current is left out of the total, the balance and the cuts). */
export interface PoolMember {
  personId: number | null;
  poolId: number | null;
  name: string;
  share: string;
  retired: boolean;
  cut: string;
  from: string | null;
  to: string | null;
  current: boolean;
  /** The cut as it stood at the end of each period whose to-date is on or before the sheet's
   *  today, periods by from-date (blank when there was none then). */
  periodCuts: PeriodCut[];
}

/** A member's cut at the end of a period: the period's name and the cut (blank for none). */
export interface PeriodCut {
  period: string;
  cut: string;
}

/** A pool on the sheet, its members in the order they were added, and its total as the store
 *  worked it out (a retired member's share counts as given). A crew is also a pool (`crew`), listed
 *  after the pools: its lead and members at equal shares, the remainder on the lead; no member can be
 *  added to it and it joins no other pool. */
export interface Pool {
  id: number;
  name: string;
  members: PoolMember[];
  totalShare: string;
  balanced: boolean;
  crew: boolean;
}

function base(sheetId: string): string {
  return `/api/sheets/${encodeURIComponent(sheetId)}/pools`;
}

/** The sheet's pools, in the order they were added. */
export function listPools(sheetId: string): Promise<Pool[]> {
  return getJson<Pool[]>(base(sheetId));
}

/** Add a pool; refused when blank or the name is already used. Answers the pool added. */
export function addPool(sheetId: string, name: string): Promise<Pool> {
  return postJson<Pool>(base(sheetId), { name });
}

/** What joins a pool: a person, or another pool. */
export type MemberRef = { personId: number } | { poolId: number };

/** Add a person or another pool to a pool with a share; refused when already in it, the share is
 *  bad, or (for a pool) it is already a member of a pool, would contain itself, or the chain of
 *  pools would be more than three deep, or the to-date is before the from-date. The dates are
 *  optional (blank for none). Answers the pool. */
export function addPoolMember(
  sheetId: string,
  poolId: number,
  member: MemberRef,
  share: string,
  from: string,
  to: string,
): Promise<Pool> {
  return postJson<Pool>(`${base(sheetId)}/${poolId}/members`, {
    ...member,
    share,
    from: from.trim() || null,
    to: to.trim() || null,
  });
}

/** Hundredths of a percent from a share with at most two decimals, more than 0.00 and at most
 *  100.00; null when it is not one. */
export function parseShare(text: string): number | null {
  const m = /^(\d{1,3})(?:\.(\d{1,2}))?$/.exec(text.trim());
  if (!m) return null;
  const v = Number(m[1]) * 100 + Number((m[2] ?? '').padEnd(2, '0'));
  return v > 0 && v <= 10000 ? v : null;
}

/** Hundredths of a percent as two decimals. */
export function formatShare(hundredths: number): string {
  return `${Math.floor(hundredths / 100)}.${String(hundredths % 100).padStart(2, '0')}`;
}
