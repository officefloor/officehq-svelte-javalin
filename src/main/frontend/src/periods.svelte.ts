// The active sheet's periods: a name (unique on the sheet) and a from and to date (YYYY-MM-DD),
// inclusive, no two overlapping. A claim belongs to the period whose dates contain its due-by (as fixed when it was added), or to none.
import { getJson, postJson } from './api/http';
import { session } from './session.svelte';
import { claims, cents, counts, inHold, liveHolds, isDeferred, isOpen, type Claim, type ClaimStatus, type Hold } from './claims.svelte';
import { people, type Person } from './people.svelte';
import { claimDueCents } from './rates.svelte';

export type Period = { id: number; name: string; from: string; to: string;
  /** Whether the period is closed: no claim dated in it can be added, edited or have its status changed. */
  closed: boolean;
  /** Whether the period is soft-closed: its figures are fixed as for a close, but claims dated in it can
   * still be added, edited and have their status changed (`closed` is then false). */
  soft: boolean;
  /** The due-total fixed when the period was closed or soft-closed (two decimals); null while it is open. */
  total: string | null;
  /** Each person's due-total fixed when the period was closed (by person id, two decimals); a person
   * not in it (added later) has 0.00. Empty while the period is open. */
  people: Record<string, string>;
  /** Each person's carried figure fixed with their due-total when the period was closed or soft-closed
   * (by person id, two decimals); a person not in it has 0.00. Empty while the period is open. */
  carried: Record<string, string>;
  /** Each person's opening balances pasted for the period, added up (by person id, two decimals); they
   * add to the person's carried figure while it is open (a close fixes them into `carried`). */
  openings?: Record<string, string>;
  /** The most OPEN or PENDING claims a person may have due in the period; null for no cap. */
  cap: number | null;
  /** Whether a steward has locked the period: a locked period cannot be reopened. */
  locked?: boolean;
  /** Each pool member's cut fixed when the period was closed or soft-closed (by pool name, then member key,
   * two decimals); a member not in it had no cut then. Empty while the period is open. */
  cuts?: Record<string, Record<string, string>> };

/** `list` is ordered by from-date. */
export const periods = $state<{ sheet: string | null; list: Period[] }>({ sheet: null, list: [] });

/** The period whose dates contain `date`; undefined when none does. */
export function periodOf(date: string): Period | undefined {
  return periods.list.find((p) => p.from <= date && date <= p.to);
}

/** The status a claim had at the end of `day`, as its status log records it (the log's dates are the
 *  sheet's today when each change was made); null when it was not yet added then. */
export function statusAt(c: Claim, day: string): ClaimStatus | null {
  if (c.log.length === 0) return c.status;
  let status: ClaimStatus | null = null;
  for (const l of c.log) if (l.date <= day) status = l.status;
  return status;
}

/** Whether a claim counts in a period ending `day`: by the status it had then (SETTLED, or open and
 *  either bound by a statement or, while still open now, outside its person's `holds`), and not deferred now. */
export function countsAt(c: Claim, day: string, holds: Hold[]): boolean {
  const status = statusAt(c, day);
  if (isDeferred(c)) return false;
  if (status === 'SETTLED') return true;
  if (status !== 'OPEN' && status !== 'PENDING') return false;
  const bound = c.stated;
  // A retirement keeps out only a claim still open now: one since settled or voided counts by its status then.
  return bound || !(isOpen(c) && inHold(holds, c.date));
}

/** A person's due-total for a period in cents: the figures (as shown now) of their claims whose due-by
 * falls in it and that counted at the end of its last day; for a closed period, the figure fixed when
 * it was closed or soft-closed (0 for a person added later). */
export function personPeriodDueCents(person: Person, p: Period): number {
  if (p.closed || p.soft) {
    const fixed = p.people?.[String(person.id)];
    return fixed === undefined ? 0 : cents(fixed);
  }
  let sum = 0;
  for (const c of claims.list) {
    if (c.personId !== person.id || c.dueBy < p.from || c.dueBy > p.to) continue;
    if (countsAt(c, p.to, liveHolds(person))) sum += claimDueCents(c, person.grades) ?? 0;
  }
  return sum;
}

/** A person's carried figure for a period in cents: the figures (as shown now) of their claims that
 * belong to a period ending before `p` starts, that counted at the end of `p`'s last day and were then
 * still OPEN or PENDING (by the status log), plus their opening balances for `p`; for a closed or soft-closed period, the figure fixed when
 * it was closed (0 for a person added later). */
export function personPeriodCarriedCents(person: Person, p: Period): number {
  if (p.closed || p.soft) {
    const fixed = p.carried?.[String(person.id)];
    return fixed === undefined ? 0 : cents(fixed);
  }
  const holds = liveHolds(person);
  const opening = p.openings?.[String(person.id)];
  let sum = opening === undefined ? 0 : cents(opening);
  for (const c of claims.list) {
    if (c.personId !== person.id) continue;
    const own = periodOf(c.dueBy);
    if (!own || own.to >= p.from) continue;
    const status = statusAt(c, p.to);
    if (status !== 'OPEN' && status !== 'PENDING') continue;
    if (countsAt(c, p.to, holds)) sum += claimDueCents(c, person.grades) ?? 0;
  }
  return sum;
}

/** A period's due-total in cents: the sum of every person's due-total for it. */
export function periodDueCents(p: Period): number {
  return people.list.reduce((sum, person) => sum + personPeriodDueCents(person, p), 0);
}

/** A period's classic due-total in cents: the figures (as shown now) of the claims whose due-by falls in it,
 * each counted by its status now ({@link counts}: OPEN, PENDING and SETTLED); for a closed or soft-closed
 * period, the figure fixed when it was closed. */
export function classicPeriodDueCents(p: Period): number {
  if (p.closed || p.soft) return people.list.reduce((sum, person) => sum + personPeriodDueCents(person, p), 0);
  let sum = 0;
  for (const person of people.list) {
    const holds = liveHolds(person);
    for (const c of claims.list) {
      if (c.personId !== person.id || c.dueBy < p.from || c.dueBy > p.to) continue;
      if (counts(c, holds)) sum += claimDueCents(c, person.grades) ?? 0;
    }
  }
  return sum;
}

/** How many claims belong to the period (their due-by falls in it), VOID and DELETED claims left out. */
export function periodClaimCount(p: Period): number {
  return claims.list.filter((c) => c.dueBy >= p.from && c.dueBy <= p.to && c.status !== 'VOID' && c.status !== 'DELETED').length;
}

/** The closed period whose dates contain `date`; undefined when none does. */
export function closedPeriodOf(date: string): Period | undefined {
  const p = periodOf(date);
  return p?.closed ? p : undefined;
}

/** Re-read the periods of `sheet` from the store; a reply for a sheet no longer active is dropped. */
export async function loadPeriods(sheet: string): Promise<void> {
  if (periods.sheet !== sheet) {
    periods.sheet = sheet;
    periods.list = [];
  }
  const list = await getJson<Period[]>(`/api/sheets/${encodeURIComponent(sheet)}/periods`);
  if (session.sheet === sheet) {
    periods.sheet = sheet;
    periods.list = list;
  }
}

/** Add a period, with `cap` (blank for none) on the open claims a person may have in it; refused (rejects)
 * for a name already used, dates overlapping another period or a cap not a whole number of at least 1. */
export async function addPeriod(name: string, from: string, to: string, cap = ''): Promise<void> {
  const sheet = session.sheet;
  const p = await postJson<Period>('/api/periods', { sheet, user: session.user, name, from, to, cap });
  if (periods.sheet !== sheet) return;
  periods.list = [...periods.list, p].sort((a, b) => a.from.localeCompare(b.from));
}

/** Generate one period per calendar month from `from`'s month to `to`'s month (a blank date is the
 * sheet's today), leaving out a month whose name is taken or whose days overlap a period; resolves to
 * how many were made. Refused (rejects) for a to-date before the from-date. */
export async function generatePeriods(from: string, to: string): Promise<number> {
  const sheet = session.sheet;
  const made = await postJson<Period[]>('/api/periods/generate', { sheet, user: session.user, from, to });
  if (periods.sheet === sheet) {
    periods.list = [...periods.list, ...made].sort((a, b) => a.from.localeCompare(b.from));
  }
  return made.length;
}

/** Generate the twelve monthly periods of the fiscal year FY`year` (by the sheet's fiscal start month),
 * exactly as the month generator makes them; resolves to how many were made. Refused (rejects) for a bad year. */
export async function generateFiscalYear(year: string): Promise<number> {
  const sheet = session.sheet;
  const made = await postJson<Period[]>('/api/periods/generate-fy', { sheet, user: session.user, year });
  if (periods.sheet === sheet) {
    periods.list = [...periods.list, ...made].sort((a, b) => a.from.localeCompare(b.from));
  }
  return made.length;
}

/** Generate the four calendar quarters of `year`, named <yyyy>-Q1 to <yyyy>-Q4, each as the period form
 * adds it (one whose name is taken or whose days overlap a period is left out); resolves to how many were
 * made. Refused (rejects) for a bad year. */
export async function generateQuarters(year: string): Promise<number> {
  const sheet = session.sheet;
  const made = await postJson<Period[]>('/api/periods/generate-quarters', { sheet, user: session.user, year });
  if (periods.sheet === sheet) {
    periods.list = [...periods.list, ...made].sort((a, b) => a.from.localeCompare(b.from));
  }
  return made.length;
}

/** Close a period (open or soft-closed), fixing its due-total afresh; refused (rejects) for a period already closed. */
export async function closePeriod(id: number): Promise<void> {
  const sheet = session.sheet;
  const p = await postJson<Period>(`/api/periods/${id}/close`, { sheet, user: session.user });
  if (periods.sheet !== sheet) return;
  const i = periods.list.findIndex((x) => x.id === id);
  if (i >= 0) periods.list[i] = { ...p, locked: periods.list[i].locked };
}

/** Soft-close a period, fixing its due-total and each person's figure while claims dated in it stay
 * changeable; refused (rejects) for a role that may not close, or a period already closed or soft-closed. */
export async function softClosePeriod(id: number): Promise<void> {
  const sheet = session.sheet;
  const p = await postJson<Period>(`/api/periods/${id}/soft-close`, { sheet, user: session.user });
  if (periods.sheet !== sheet) return;
  const i = periods.list.findIndex((x) => x.id === id);
  if (i >= 0) periods.list[i] = { ...p, locked: periods.list[i].locked };
}

/** Reopen a closed or soft-closed period, making its due-total live again; refused (rejects) for a user who is not a
 * steward, or a period not closed. */
export async function reopenPeriod(id: number): Promise<void> {
  const sheet = session.sheet;
  const p = await postJson<Period>(`/api/periods/${id}/reopen`, { sheet, user: session.user });
  if (periods.sheet !== sheet) return;
  const i = periods.list.findIndex((x) => x.id === id);
  if (i >= 0) periods.list[i] = { ...p, locked: periods.list[i].locked };
}

/** Lock (or, with `locked` false, unlock) a period; refused (rejects) for a user who is not a steward,
 * or a period already locked (not locked). */
export async function setPeriodLocked(id: number, locked: boolean): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ locked: boolean }>(`/api/periods/${id}/${locked ? 'lock' : 'unlock'}`, { sheet, user: session.user });
  if (periods.sheet !== sheet) return;
  const i = periods.list.findIndex((x) => x.id === id);
  if (i >= 0) periods.list[i] = { ...periods.list[i], locked: r.locked };
}

/** Paste opening balances, lines of name,period,amount (a person by name or alias, a period on the sheet,
 * an amount of two decimals, 0.00 or more), each adding to the person's carried figure for the period;
 * all go through or none (rejects). Resolves to how many lines went through. */
export async function importOpenings(text: string): Promise<number> {
  const sheet = session.sheet;
  const r = await postJson<{ added: number }>('/api/openings/paste', { sheet, user: session.user, text });
  if (sheet && periods.sheet === sheet) await loadPeriods(sheet);
  return r.added;
}

/** Roll fiscal year FY`year` over (a steward only): generates FY`year+1`'s twelve periods as the fiscal year
 * generator does and carries each person's open figure at the old year's end into the new year's first
 * period as an opening balance. Resolves to how many periods were made; refused (rejects) for a bad year,
 * a year with no periods or a user who is not a steward. */
export async function rolloverYear(year: string): Promise<number> {
  const sheet = session.sheet;
  const r = await postJson<{ made: number }>('/api/periods/rollover', { sheet, user: session.user, year });
  if (sheet && periods.sheet === sheet) await loadPeriods(sheet);
  return r.made;
}

/** Undo the sheet's last rollover (only the steward who made it, on the sheet-today it was made, and while
 * no claim belongs to a period it generated): its periods are removed and its opening balances taken back.
 * Resolves to the fiscal year it had rolled over; refused (rejects) otherwise. */
export async function undoRollover(): Promise<string> {
  const sheet = session.sheet;
  const r = await postJson<{ fy: string }>('/api/periods/rollover/undo', { sheet, user: session.user });
  if (sheet && periods.sheet === sheet) await loadPeriods(sheet);
  return r.fy;
}
