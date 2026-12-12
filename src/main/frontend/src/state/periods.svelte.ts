// The active sheet's periods: a name (unique on the sheet) and a from and to date, both inclusive;
// no two overlap. A claim belongs to the period whose dates contain its due-by (fixed when it was created), or to none.
// Loaded with the sheet's people (people.svelte.ts).
import { getJson, postJson } from '../api/http';
import { cents, claims, counts, isDeferred, isOpen, money, type Claim, type ClaimStatus } from './claims.svelte';
import { claimDueCents } from './rates.svelte';
import type { Person } from './people.svelte';

export interface Period {
  name: string;
  from: string; // yyyy-mm-dd
  to: string; // yyyy-mm-dd
  closed: boolean;
  // Soft-closed: its figures are fixed as for a closed period, but its claims can still change.
  soft: boolean;
  closedTotal: string | null; // the due-total fixed when it was closed or soft-closed
  // Each person's due-total fixed when it was closed, by person id (a person missing was added later:
  // 0.00); null while it is open.
  closedDue: Record<string, string> | null;
  // The most OPEN or PENDING claims a person may have in it; null for no cap.
  cap: number | null;
  // Each person's carried figure fixed with closedDue, by person id (a person missing: 0.00); null
  // while it is open (or when it was fixed before carried figures were: then live).
  closedCarried: Record<string, string> | null;
  // Each person's opening balances pasted for it, summed, by person id (a person missing: none);
  // they add to the live carried figure.
  openings: Record<string, string>;
  // Locked by a steward: a locked period cannot be reopened.
  locked: boolean;
}

export const periods = $state({ sheet: '', list: [] as Period[] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/periods`;
}

export function fetchPeriods(sheet: string): Promise<Period[]> {
  return getJson<Period[]>(base(sheet));
}

export async function addPeriod(name: string, from: string, to: string, cap: string): Promise<void> {
  const sheet = periods.sheet;
  const added = await postJson<Period>(base(sheet), { name, from, to, cap });
  if (periods.sheet === sheet) periods.list.push(added);
}

/** Generate one period per calendar month between two dates (blank: the sheet's today); resolves to
 *  how many were made (months already named or overlapping a period are left out); rejects when refused. */
export async function generatePeriods(from: string, to: string): Promise<number> {
  const sheet = periods.sheet;
  const res = await postJson<{ made: number; periods: Period[] }>(`${base(sheet)}/generate`, { from, to });
  if (periods.sheet === sheet) periods.list.push(...res.periods);
  return res.made;
}

/** Generate the twelve monthly periods of fiscal year `year` (yyyy) as generatePeriods does; resolves
 *  to how many were made; rejects when refused. */
export async function generateFiscalYear(year: string): Promise<number> {
  const sheet = periods.sheet;
  const res = await postJson<{ made: number; periods: Period[] }>(`${base(sheet)}/generate-fy`, { year });
  if (periods.sheet === sheet) periods.list.push(...res.periods);
  return res.made;
}

/** Roll fiscal year `year` (yyyy) over: makes the next fiscal year's periods and carries each person's open
 *  figure into its first period; resolves to how many periods were made; rejects when refused. */
export async function rollover(year: string): Promise<number> {
  const sheet = periods.sheet;
  const res = await postJson<{ made: number; periods: Period[] }>(`${base(sheet)}/rollover`, { year });
  if (periods.sheet === sheet) periods.list = res.periods;
  return res.made;
}

/** Undo the sheet's last rollover (the steward who made it, on the sheet-today it was made): removes the
 *  periods it generated and the opening balances it set; rejects when refused. */
export async function undoRollover(): Promise<void> {
  const sheet = periods.sheet;
  const res = await postJson<{ periods: Period[] }>(`${base(sheet)}/rollover/undo`, {});
  if (periods.sheet === sheet) periods.list = res.periods;
}

/** Generate the four calendar quarters of `year` (yyyy) as periods named yyyy-Q1 to yyyy-Q4, leaving out
 *  a quarter whose name is taken or that overlaps a period; resolves to how many were made; rejects when refused. */
export async function generateQuarters(year: string): Promise<number> {
  const sheet = periods.sheet;
  const res = await postJson<{ made: number; periods: Period[] }>(`${base(sheet)}/generate-quarters`, { year });
  if (periods.sheet === sheet) periods.list.push(...res.periods);
  return res.made;
}

/** Paste opening balances as lines of name,period,amount; resolves to how many lines went through;
 *  rejects (nothing stored) when any line is refused. */
export async function importOpenings(text: string): Promise<number> {
  const sheet = periods.sheet;
  const res = await postJson<{ count: number; periods: Period[] }>(
    `/api/sheets/${encodeURIComponent(sheet)}/openings-import`,
    { text },
  );
  if (periods.sheet === sheet) periods.list = res.periods;
  return res.count;
}

/** Close a period, fixing its due-total; rejects when the store refuses it. */
export async function closePeriod(name: string): Promise<void> {
  const sheet = periods.sheet;
  const closed = await postJson<Period>(`${base(sheet)}/${encodeURIComponent(name)}/close`, {});
  if (periods.sheet !== sheet) return;
  const i = periods.list.findIndex((p) => p.name === name);
  if (i >= 0) periods.list[i] = closed;
}

/** Soft-close a period, fixing its figures while its claims can still change; rejects when refused. */
export async function softClosePeriod(name: string): Promise<void> {
  const sheet = periods.sheet;
  const soft = await postJson<Period>(`${base(sheet)}/${encodeURIComponent(name)}/soft-close`, {});
  if (periods.sheet !== sheet) return;
  const i = periods.list.findIndex((p) => p.name === name);
  if (i >= 0) periods.list[i] = soft;
}

/** Reopen a closed or soft-closed period (a steward only), making its due-total live again; rejects when refused. */
export async function reopenPeriod(name: string): Promise<void> {
  const sheet = periods.sheet;
  const reopened = await postJson<Period>(`${base(sheet)}/${encodeURIComponent(name)}/reopen`, {});
  if (periods.sheet !== sheet) return;
  const i = periods.list.findIndex((p) => p.name === name);
  if (i >= 0) periods.list[i] = reopened;
}

/** Lock (or unlock) a period (a steward only); rejects when refused, or when it already is (is not) locked. */
export async function setPeriodLocked(name: string, locked: boolean): Promise<void> {
  const sheet = periods.sheet;
  const action = locked ? 'lock' : 'unlock';
  const changed = await postJson<Period>(`${base(sheet)}/${encodeURIComponent(name)}/${action}`, {});
  if (periods.sheet !== sheet) return;
  const i = periods.list.findIndex((p) => p.name === name);
  if (i >= 0) periods.list[i] = changed;
}

/** The period whose dates contain `date`; null when there is none. */
export function periodOf(date: string): Period | null {
  return periods.list.find((p) => p.from <= date && date <= p.to) ?? null;
}

/** A claim's status at the end of `date`, as its status log records it (the log's dates are the
 *  sheet's today when each change was made): the last entry on or before it; null when the claim
 *  was added after it. A claim with no log at all is taken as it is now. */
export function statusAsOf(claim: Claim, date: string): ClaimStatus | null {
  if (claim.log.length === 0) return claim.status;
  let status: ClaimStatus | null = null;
  for (const entry of claim.log) {
    if (entry.date <= date) status = entry.status;
  }
  return status;
}

/** Whether a claim counts in a period's figures: counted by the live rules (deferred, retired, …) as
 *  if it had the status it had at the end of the period's last day; a claim added after counts not. */
function countsInPeriod(claim: Claim, period: Period): boolean {
  const status = statusAsOf(claim, period.to);
  if (status === null) return false;
  // A retirement leaves out only a claim still live now: one settled or voided since counts by the status
  // it had then.
  if (!isOpen(claim) && isOpen({ ...claim, status })) return !isDeferred(claim);
  return counts({ ...claim, status });
}

/** A person's due-total for a period: the one fixed when it was closed or soft-closed (0.00 for a person added after); while open,
 *  the figures (as shown now) of their claims whose due-by falls in it and that counted at the end of
 *  its last day (a claim with no figure adds nothing). */
export function personPeriodDueCents(period: Period, person: Person): bigint {
  if ((period.closed || period.soft) && period.closedDue !== null) {
    const fixed = period.closedDue[String(person.id)];
    return fixed === undefined ? 0n : BigInt(cents(fixed));
  }
  let sum = 0n;
  for (const c of claims.list) {
    if (c.personId !== person.id || c.dueBy < period.from || c.dueBy > period.to || !countsInPeriod(c, period)) continue;
    sum += claimDueCents(c, person) ?? 0n;
  }
  return sum;
}

export function personPeriodDue(period: Period, person: Person): string {
  return money(Number(personPeriodDueCents(period, person)));
}

/** How many claims belong to a period: those whose due-by falls in it, VOID and DELETED claims left out. */
export function periodClaimCount(period: Period): number {
  return claims.list.filter(
    (c) => c.dueBy >= period.from && c.dueBy <= period.to && c.status !== 'VOID' && c.status !== 'DELETED'
  ).length;
}

/** A period's due-total: the sum of the people's figures for it. */
export function periodDue(period: Period, people: Person[]): string {
  return money(Number(periodDueCents(period, people)));
}

function periodDueCents(period: Period, people: Person[]): bigint {
  let sum = 0n;
  for (const person of people) sum += personPeriodDueCents(period, person);
  return sum;
}

/** A period's due-total minus that of the period before it by start date; '' for the earliest. */
export function periodChange(period: Period, people: Person[]): string {
  let previous: Period | null = null;
  for (const p of periods.list) {
    if (p.from < period.from && (previous === null || p.from > previous.from)) previous = p;
  }
  if (previous === null) return '';
  return money(Number(periodDueCents(period, people) - periodDueCents(previous, people)));
}

/** A period's classic due-total: the figure fixed when it was closed or soft-closed; while open, the
 *  figures (as shown now) of the claims whose due-by falls in it that count by their status now
 *  (OPEN, SETTLED and PENDING; a claim with no figure adds nothing). */
export function classicPeriodDue(period: Period, people: Person[]): string {
  if ((period.closed || period.soft) && period.closedTotal !== null) return money(cents(period.closedTotal));
  let sum = 0n;
  for (const person of people) {
    for (const c of claims.list) {
      if (c.personId !== person.id || c.dueBy < period.from || c.dueBy > period.to || !counts(c)) continue;
      sum += claimDueCents(c, person) ?? 0n;
    }
  }
  return money(Number(sum));
}

/** A person's carried figure for a period: the one fixed when it was closed or soft-closed (0.00 for
 *  a person added after); while open, the figures (as shown now) of their claims that count,
 *  which belong to a period ending before this one starts and were still OPEN or PENDING at the end
 *  of this period's last day (by the status log, as the period figures count), plus their opening
 *  balances pasted for it. */
export function personPeriodCarriedCents(period: Period, person: Person): bigint {
  if ((period.closed || period.soft) && period.closedCarried) {
    const fixed = period.closedCarried[String(person.id)];
    return fixed === undefined ? 0n : BigInt(cents(fixed));
  }
  let sum = 0n;
  for (const c of claims.list) {
    if (c.personId !== person.id) continue;
    const home = periodOf(c.dueBy);
    if (home === null || home.to >= period.from) continue;
    const status = statusAsOf(c, period.to);
    if (status !== 'OPEN' && status !== 'PENDING') continue;
    if (!countsInPeriod(c, period)) continue;
    sum += claimDueCents(c, person) ?? 0n;
  }
  const opening = period.openings[String(person.id)];
  if (opening !== undefined) sum += BigInt(cents(opening));
  return sum;
}

export function personPeriodCarried(period: Period, person: Person): string {
  return money(Number(personPeriodCarriedCents(period, person)));
}
