// The periods of the active sheet, earliest first. Shared reactive state.
import { getJson, postJson } from './api/http';
import { session } from './session.svelte';
import { people, retiredNow, liveClaims, type Person } from './people.svelte';
import { claimsOf, isDeferred, type Claim, type ClaimStatus } from './claims.svelte';
import { claimDueCents, hundredths } from './rates.svelte';

/** A period: a name unique on the sheet, and a from and to date (yyyy-mm-dd), both inclusive.
 *  Once `closed`, its due-total is fixed at `closedTotal`, the figure it had when it was closed, and
 *  each person's figure for it at `personTotals` (by person id; a person added later has none). */
export type Period = {
  id: number; name: string; from: string; to: string; closed: boolean; closedTotal: string | null;
  /** Soft-closed: its figures are fixed as when closed, but claims due in it can still change. */
  soft: boolean;
  /** The most OPEN or PENDING claims each person may have in it, or null for no cap. */
  cap: number | null;
  /** Locked by a steward: while locked it cannot be reopened. */
  locked: boolean;
  personTotals?: Record<string, string>;
  /** Each person's carried figure, fixed when the period was (soft-)closed (by person id). */
  personCarried?: Record<string, string>;
  /** Each person's opening balance for it (by person id), added to their carried figure. */
  personOpening?: Record<string, string>;
};

export const periods = $state({ sheet: '', list: [] as Period[] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/periods`;
}

/** Re-read the periods of `sheet` from the store. A reply for a sheet no longer active is dropped. */
export async function loadPeriods(sheet: string): Promise<void> {
  if (periods.sheet !== sheet) {
    periods.sheet = sheet;
    periods.list = [];
  }
  if (!sheet) return;
  const list = await getJson<Period[]>(base(sheet));
  if (session.sheet === sheet) periods.list = list;
}

/** Adds a period (`cap` blank for none); the store refuses a name in use, from after to, a cap that is
 *  not a whole number of at least 1, or dates overlapping another period. */
export async function addPeriod(name: string, from: string, to: string, cap = ''): Promise<Period> {
  const sheet = session.sheet;
  const p = await postJson<Period>(base(sheet), { name, from, to, cap }, session.user);
  if (session.sheet === sheet && !periods.list.some((x) => x.id === p.id)) {
    periods.list = [...periods.list, p].sort((a, b) => a.from.localeCompare(b.from));
  }
  return p;
}

/** Adds the amount of every line of `text` (name,period,amount) to that person's opening balance for
 *  that period, or none when any line is refused; then re-reads the periods. Answers how many lines
 *  went through. */
export async function importOpenings(text: string): Promise<number> {
  const sheet = session.sheet;
  const res = await postJson<{ set: number }>(`${base(sheet)}/openings`, { text }, session.user);
  await loadPeriods(sheet);
  return res.set;
}

/** Generates one period per calendar month from `from`'s month to `to`'s month (blank dates are the
 *  sheet's today), leaving out a month whose name is in use or whose days overlap a period; the store
 *  refuses a to-date before the from-date. Re-reads the periods and answers how many were made. */
export async function generatePeriods(from: string, to: string): Promise<number> {
  const sheet = session.sheet;
  const res = await postJson<{ made: number }>(`${base(sheet)}/generate`, { from, to }, session.user);
  await loadPeriods(sheet);
  return res.made;
}

/** Generates the twelve monthly periods of fiscal year FY`year` (from the sheet's fiscal start
 *  month), exactly as `generatePeriods` does; the store refuses a year that is not yyyy. Re-reads
 *  the periods and answers how many were made. */
export async function generateFiscalYear(year: string): Promise<number> {
  const sheet = session.sheet;
  const res = await postJson<{ made: number }>(`${base(sheet)}/generate-fy`, { year }, session.user);
  await loadPeriods(sheet);
  return res.made;
}

/** Rolls fiscal year FY`year` over: generates the next fiscal year's twelve periods and carries each
 *  person's open figure at the end of the old year into the new year's first period. The store
 *  refuses a bad year, a year with no periods and anyone but a steward. Re-reads the periods (and
 *  their openings) and answers how many periods were made. */
export async function rolloverYear(year: string): Promise<number> {
  const sheet = session.sheet;
  const res = await postJson<{ made: number }>(`${base(sheet)}/rollover`, { year }, session.user);
  await loadPeriods(sheet);
  return res.made;
}

/** Undoes the sheet's last rollover: removes the periods it generated and takes back the opening
 *  balances it set. The store refuses it on a later sheet-today than it was made, for anyone but the
 *  steward who made it, once undone, and when a claim belongs to a period it generated. Re-reads the
 *  periods (and their openings). */
export async function undoRollover(): Promise<void> {
  const sheet = session.sheet;
  await postJson<{ undone: boolean }>(`${base(sheet)}/rollover/undo`, {}, session.user);
  await loadPeriods(sheet);
}

/** Generates the four calendar quarters of `year`, named `year`-Q1 to `year`-Q4, leaving out a
 *  quarter whose name is in use or whose days overlap a period; the store refuses a year that is
 *  not yyyy. Re-reads the periods and answers how many were made. */
export async function generateQuarters(year: string): Promise<number> {
  const sheet = session.sheet;
  const res = await postJson<{ made: number }>(`${base(sheet)}/generate-quarters`, { year }, session.user);
  await loadPeriods(sheet);
  return res.made;
}

/** Closes a period, fixing its due-total; the store refuses one already closed. */
export async function closePeriod(id: number): Promise<Period> {
  const sheet = session.sheet;
  const p = await postJson<Period>(`${base(sheet)}/${id}/close`, {}, session.user);
  if (session.sheet === sheet) periods.list = periods.list.map((x) => (x.id === p.id ? p : x));
  return p;
}

/** Soft-closes an open period, fixing its figures; the store refuses one already (soft-)closed. */
export async function softClosePeriod(id: number): Promise<Period> {
  const sheet = session.sheet;
  const p = await postJson<Period>(`${base(sheet)}/${id}/soft-close`, {}, session.user);
  if (session.sheet === sheet) periods.list = periods.list.map((x) => (x.id === p.id ? p : x));
  return p;
}

/** Whether a period's figures are fixed: closed or soft-closed. */
export function isFixed(p: Period): boolean {
  return p.closed || p.soft;
}

/** Reopens a closed period, making its due-total live again; only a steward may, and the store
 *  refuses one that is not closed. */
export async function reopenPeriod(id: number): Promise<Period> {
  const sheet = session.sheet;
  const p = await postJson<Period>(`${base(sheet)}/${id}/reopen`, {}, session.user);
  if (session.sheet === sheet) periods.list = periods.list.map((x) => (x.id === p.id ? p : x));
  return p;
}

/** Locks (or, with `locked` false, unlocks) a period; only a steward may, and the store refuses
 *  locking one already locked or unlocking one that is not locked. */
export async function setPeriodLocked(id: number, locked: boolean): Promise<Period> {
  const sheet = session.sheet;
  const p = await postJson<Period>(`${base(sheet)}/${id}/${locked ? 'lock' : 'unlock'}`, {}, session.user);
  if (session.sheet === sheet) periods.list = periods.list.map((x) => (x.id === p.id ? { ...x, locked: p.locked } : x));
  return p;
}

/** The period whose dates contain `date`, or undefined when none does. A claim belongs to the period
 *  containing its due-by: `periodOf(c.dueBy)`. */
export function periodOf(date: string): Period | undefined {
  return periods.list.find((p) => p.from <= date && date <= p.to);
}

/** A claim's status at the end of `day` (yyyy-mm-dd), from its status log (whose dates are the
 *  sheet's today when each change was made): the last status logged on or before that day, or
 *  undefined when the claim was added after it. */
export function statusAsOf(c: Claim, day: string): ClaimStatus | undefined {
  let found: ClaimStatus | undefined;
  for (const line of c.log) {
    const m = /^(\S+) by .* on (\d{4}-\d{2}-\d{2}) due=/.exec(line);
    if (m && m[2] <= day) found = m[1] as ClaimStatus;
  }
  return found;
}

/** Whether a claim counts in a period's figures: by the status it had at the end of the period's
 *  last day, under the live rules (SETTLED; OPEN or PENDING bound by a statement; OPEN or PENDING not of a person past their retirement date, while still OPEN or PENDING), never while it is deferred. */
function countsInPeriod(c: Claim, person: Person, period: Period): boolean {
  if (isDeferred(c)) return false;
  const status = statusAsOf(c, period.to);
  return status === 'SETTLED' || ((status === 'OPEN' || status === 'PENDING') && c.stated)
    || ((status === 'OPEN' || status === 'PENDING')
      && !((c.status === 'OPEN' || c.status === 'PENDING') && retiredNow(person)));
}

/** A person's due-total for a period: the dues (as shown now) of their claims due by a day in it that count
 *  by their status at the period's end, added up; a due that is n/a adds nothing. A closed period
 *  keeps the figure the person had when it was closed (0.00 for a person added since). */
export function personPeriodDueCents(period: Period, person: Person): bigint {
  if (isFixed(period) && period.personTotals) {
    const fixed = period.personTotals[String(person.id)];
    return fixed === undefined ? 0n : hundredths(fixed);
  }
  let cents = 0n;
  for (const c of claimsOf(person.id)) {
    if (period.from <= c.dueBy && c.dueBy <= period.to && countsInPeriod(c, person, period)) {
      cents += claimDueCents(c, person) ?? 0n;
    }
  }
  return cents;
}

/** A period's due-total: the people's figures for it added up. */
export function periodDueCents(period: Period): bigint {
  if (isFixed(period) && !period.personTotals && period.closedTotal !== null) return hundredths(period.closedTotal);
  let cents = 0n;
  for (const person of people.list) cents += personPeriodDueCents(period, person);
  return cents;
}

/** How many claims belong to a period (their due-by falls in it), VOID and DELETED ones left out. */
export function periodClaimCount(period: Period): number {
  let n = 0;
  for (const person of people.list) {
    for (const c of claimsOf(person.id)) {
      if (period.from <= c.dueBy && c.dueBy <= period.to && c.status !== 'VOID' && c.status !== 'DELETED') n++;
    }
  }
  return n;
}

/** A period's classic due-total: the dues (as shown now) of every claim due by a day in it whose
 *  status now is OPEN, SETTLED or PENDING and that counts in the live totals now (see liveClaims: not
 *  held, retired or deferred), added up; a due that is n/a adds nothing. A closed period shows the
 *  figure fixed when it closed (as periodDueCents). */
export function classicPeriodDueCents(period: Period): bigint {
  if (isFixed(period)) return periodDueCents(period);
  let cents = 0n;
  for (const person of people.list) {
    for (const c of liveClaims(person, claimsOf(person.id))) {
      if (period.from <= c.dueBy && c.dueBy <= period.to
        && (c.status === 'OPEN' || c.status === 'SETTLED' || c.status === 'PENDING')) {
        cents += claimDueCents(c, person) ?? 0n;
      }
    }
  }
  return cents;
}

/** A person's carried figure for a period: the dues (as shown now) of their claims that count which
 *  belong to a period ending before this one starts and were still OPEN or PENDING at the end of this
 *  period (by the status log, under the same rules as the period figures), added up; a due that is
 *  n/a adds nothing, plus their opening balance pasted for it. A closed or soft-closed period keeps the figure the person had when it was
 *  closed (0.00 for a person added since). */
export function personPeriodCarriedCents(period: Period, person: Person): bigint {
  if (isFixed(period) && period.personCarried) {
    const fixed = period.personCarried[String(person.id)];
    return fixed === undefined ? 0n : hundredths(fixed);
  }
  const opening = period.personOpening?.[String(person.id)];
  let cents = opening === undefined ? 0n : hundredths(opening);
  for (const c of claimsOf(person.id)) {
    const home = periodOf(c.dueBy);
    if (!home || home.to >= period.from) continue;
    const status = statusAsOf(c, period.to);
    if ((status === 'OPEN' || status === 'PENDING') && countsInPeriod(c, person, period)) {
      cents += claimDueCents(c, person) ?? 0n;
    }
  }
  return cents;
}
