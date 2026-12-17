// The active sheet's periods: a name (unique on the sheet) and a from and to date, both inclusive,
// no two overlapping. A claim belongs to the period whose dates contain its due-by (fixed at creation), or to none.
import { getJson, postJson } from './api/http';
import { cents, counts, countsAtEnd, statusAt, type Person } from './people.svelte';
import { claimDue, dueBy } from './rates.svelte';

export type Period = { id: number; name: string; from: string; to: string;
  /** Closed: its due-total is fixed (closedTotal) and, unless soft, its claims can no longer change. */
  closed: boolean; closedTotal: string | null;
  /** Soft-closed (with closed): figures fixed, but its claims can still be added and changed. */
  soft: boolean;
  /** When closed: each person's due-total for it, fixed at closing, by person id. */
  personTotals: Record<string, string>;
  /** When closed: each person's carried figure for it, fixed at closing, by person id. */
  personCarried: Record<string, string>;
  /** The most OPEN or PENDING claims a person may have in it, or null for none. */
  cap: number | null;
  /** Each person's opening balance for it (part of their carried figure), by person id. */
  personOpenings: Record<string, string>;
  /** Locked by a steward: it cannot be reopened until unlocked. */
  locked: boolean;
  /** When closed (or soft-closed): every pool member's cut fixed at closing, by pool id (a crew's
   *  id negated) then member key; a pool that showed no cuts then has none. */
  poolCuts?: Record<string, Record<string, string>> };

/** Every period of the sheet, by from-date. */
export const periods = $state<{ list: Period[] }>({ list: [] });

const DATE = /^\d{4}-\d{2}-\d{2}$/;

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/periods`;
}

function ordered(list: Period[]): Period[] {
  return [...list].sort((a, b) => a.from.localeCompare(b.from));
}

/** Re-read the sheet's periods from the store. */
export async function loadPeriods(sheet: string): Promise<void> {
  periods.list = ordered(await getJson<Period[]>(base(sheet)));
}

/**
 * Add a period; a blank from-date takes the sheet's today, a blank cap is none. The server refuses
 * a clash.
 */
export async function addPeriod(sheet: string, name: string, from: string, to: string, cap = ''): Promise<void> {
  const n = name.trim();
  const f = from.trim();
  const t = to.trim();
  const k = cap.trim();
  if (!n) throw new Error('Enter a period name.');
  if (f && !DATE.test(f)) throw new Error('Enter the from-date as YYYY-MM-DD.');
  if (!t) throw new Error('Enter the to-date.');
  if (!DATE.test(t)) throw new Error('Enter the to-date as YYYY-MM-DD.');
  if (f && t < f) throw new Error('The to-date must be on or after the from-date.');
  if (k && (!/^\d+$/.test(k) || Number(k) < 1)) throw new Error('Enter the cap as a whole number of at least 1, or leave it blank.');
  const created = await postJson<Period>(base(sheet), { name: n, from: f, to: t, cap: k });
  periods.list = ordered([...periods.list, created]);
}

/**
 * Generate one period per calendar month from the from-date's month to the to-date's month, named
 * yyyy-mm; months already named or overlapping a period are left out. Blank dates take the sheet's
 * today. Returns how many were made.
 */
export async function generatePeriods(sheet: string, from: string, to: string): Promise<number> {
  const f = from.trim();
  const t = to.trim();
  if (f && !DATE.test(f)) throw new Error('Enter the from-date as YYYY-MM-DD.');
  if (t && !DATE.test(t)) throw new Error('Enter the to-date as YYYY-MM-DD.');
  if (f && t && t < f) throw new Error('The to-date must be on or after the from-date.');
  const res = await postJson<{ made: number; periods: Period[] }>(`${base(sheet)}/generate`, { from: f, to: t });
  periods.list = ordered([...periods.list, ...res.periods]);
  return res.made;
}

/**
 * Generate the twelve monthly periods of fiscal year FY<year> (from the sheet's fiscal year start
 * month), exactly as generatePeriods does. Returns how many were made.
 */
export async function generateFiscalYear(sheet: string, year: string): Promise<number> {
  const y = year.trim();
  if (!/^\d{4}$/.test(y)) throw new Error('Enter the fiscal year as YYYY.');
  const res = await postJson<{ made: number; periods: Period[] }>(`${base(sheet)}/generate-fy`, { year: y });
  periods.list = ordered([...periods.list, ...res.periods]);
  return res.made;
}

/**
 * Generate the four calendar quarters of <year> as periods named <year>-Q1 to <year>-Q4; a quarter
 * already named or overlapping a period is left out. Returns how many were made.
 */
export async function generateQuarters(sheet: string, year: string): Promise<number> {
  const y = year.trim();
  if (!/^\d{4}$/.test(y)) throw new Error('Enter the year as YYYY.');
  const res = await postJson<{ made: number; periods: Period[] }>(`${base(sheet)}/generate-quarters`, { year: y });
  periods.list = ordered([...periods.list, ...res.periods]);
  return res.made;
}

/** Close a period, fixing its due-total; the server refuses a period already closed. */
export async function closePeriod(sheet: string, period: Period): Promise<void> {
  const closed = await postJson<Period>(`${base(sheet)}/${period.id}/close`, {});
  periods.list = periods.list.map((p) => (p.id === closed.id ? closed : p));
}

/** Soft-close a period, fixing its figures while its claims stay changeable; the server refuses a period already closed or soft-closed. */
export async function softClosePeriod(sheet: string, period: Period): Promise<void> {
  const closed = await postJson<Period>(`${base(sheet)}/${period.id}/soft-close`, {});
  periods.list = periods.list.map((p) => (p.id === closed.id ? closed : p));
}

/** Reopen a closed period, making its due-total live again; only a role the permission matrix allows may (by default, a steward). */
export async function reopenPeriod(sheet: string, period: Period): Promise<void> {
  const opened = await postJson<Period>(`${base(sheet)}/${period.id}/reopen`, {});
  periods.list = periods.list.map((p) => (p.id === opened.id ? opened : p));
}

/** Lock a period so it cannot be reopened; only a steward may, and the server refuses a period already locked. */
export async function lockPeriod(sheet: string, period: Period): Promise<void> {
  periods.list = ordered(await postJson<Period[]>(`${base(sheet)}/${period.id}/lock`, {}));
}

/** Unlock a locked period; only a steward may, and the server refuses a period that is not locked. */
export async function unlockPeriod(sheet: string, period: Period): Promise<void> {
  periods.list = ordered(await postJson<Period[]>(`${base(sheet)}/${period.id}/unlock`, {}));
}

/**
 * Paste opening balances, lines of name,period,amount; the server checks every line first and
 * refuses the whole paste on any error. Returns how many lines went through.
 */
export async function importOpenings(sheet: string, text: string): Promise<number> {
  if (!text.trim()) throw new Error('Paste at least one line of name,period,amount.');
  const { added } = await postJson<{ added: number }>(`/api/sheets/${encodeURIComponent(sheet)}/openings/import`, { text });
  await loadPeriods(sheet);
  return added;
}

/**
 * Roll fiscal year FY<year> over (a steward only): generates the next fiscal year's twelve periods
 * as generateFiscalYear does and carries each person's open figure into the new year's first period
 * as an opening. Returns how many periods were made.
 */
export async function rollover(sheet: string, year: string): Promise<number> {
  const y = year.trim();
  if (!/^\d{4}$/.test(y)) throw new Error('Enter the fiscal year as YYYY.');
  const { made } = await postJson<{ made: number }>(`${base(sheet)}/rollover`, { year: y });
  await loadPeriods(sheet);
  return made;
}

/**
 * Undoes the sheet's last rollover (only its steward, on the sheet-today it was made, while no claim
 * belongs to a period it generated): its periods are removed and its openings taken back.
 */
export async function undoRollover(sheet: string): Promise<void> {
  await postJson<{ removed: number }>(`${base(sheet)}/rollover/undo`, {});
  await loadPeriods(sheet);
}

/** The period whose dates contain the date (for a claim, pass its due-by), or undefined with none. */
export function periodOf(date: string): Period | undefined {
  return periods.list.find((p) => p.from <= date && date <= p.to);
}

/**
 * A person's due-total for a period, in cents: the due, as shown now, of their claims whose due-by falls in it
 * that counted at the end of its last day by their status logs; when
 * the period is closed, the figure fixed at closing (0 for a person added after it closed).
 */
export function personPeriodDue(period: Period, person: Person): number {
  if (period.closed) {
    const fixed = period.personTotals?.[String(person.id)];
    return fixed === undefined ? 0 : cents(fixed);
  }
  let sum = 0;
  for (const c of person.claims) {
    if (countsAtEnd(c, person, period.to) && period.from <= dueBy(c) && dueBy(c) <= period.to) sum += claimDue(c, person) ?? 0;
  }
  return sum;
}

/**
 * A person's carried figure for a period, in cents: the due, as shown now, of their claims that count
 * which belong to a period ending before this one starts and were still OPEN or PENDING at the end
 * of this period's last day by their status logs, plus their opening balance for it; when the
 * period is closed (or soft-closed), the
 * figure fixed at closing (0 for a person added after it closed).
 */
export function personPeriodCarried(period: Period, person: Person): number {
  if (period.closed) {
    const fixed = period.personCarried?.[String(person.id)];
    return fixed === undefined ? 0 : cents(fixed);
  }
  const opening = period.personOpenings?.[String(person.id)];
  let sum = opening === undefined ? 0 : cents(opening);
  for (const c of person.claims) {
    const home = periodOf(dueBy(c));
    if (!home || home.to >= period.from) continue;
    const status = statusAt(c, period.to);
    if ((status === 'OPEN' || status === 'PENDING') && countsAtEnd(c, person, period.to)) sum += claimDue(c, person) ?? 0;
  }
  return sum;
}

/** A period's due-total, in cents: the sum of the people's figures for it. */
export function periodDue(period: Period, list: Person[]): number {
  return list.reduce((sum, p) => sum + personPeriodDue(period, p), 0);
}

/**
 * A person's classic due-total for a period, in cents: the due, as shown now, of their claims whose
 * due-by falls in it that count by their status now (OPEN, PENDING and SETTLED, as every live total
 * counts them); when the period is closed, the figure fixed at closing.
 */
export function personPeriodClassicDue(period: Period, person: Person): number {
  if (period.closed) return personPeriodDue(period, person);
  let sum = 0;
  for (const c of person.claims) {
    if (counts(c, person) && period.from <= dueBy(c) && dueBy(c) <= period.to) sum += claimDue(c, person) ?? 0;
  }
  return sum;
}

/** A period's classic due-total, in cents: the sum of the people's classic figures for it. */
export function periodClassicDue(period: Period, list: Person[]): number {
  return list.reduce((sum, p) => sum + personPeriodClassicDue(period, p), 0);
}

/**
 * How many claims belong to a period: those whose due-by falls in it, VOID and DELETED claims left
 * out (whatever their status otherwise, and whether or not the period is closed).
 */
export function periodClaimCount(period: Period, list: Person[]): number {
  let n = 0;
  for (const person of list) {
    for (const c of person.claims) {
      if (c.status === 'VOID' || c.status === 'DELETED') continue;
      const d = dueBy(c);
      if (period.from <= d && d <= period.to) n++;
    }
  }
  return n;
}
