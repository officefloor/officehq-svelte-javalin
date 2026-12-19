import { getJson, postJson } from './http';
import { cents, counts, isOpen, type Claim, type ClaimStatus } from './claims';
import { claimDueCents, type DatedValue, type Late, type Rates } from './rates';
import { liveClaims, type Person } from './people';

/** A period on a sheet: a name unique on the sheet, and a from and to date, both inclusive. */
export interface Period {
  id: number;
  name: string;
  /** YYYY-MM-DD */
  from: string;
  /** YYYY-MM-DD */
  to: string;
  /** Whether the period is closed: no claim due by a day in it can then change. */
  closed: boolean;
  /** The due-total fixed when the period was closed, two decimals; null while it is open. */
  closedTotal: string | null;
  /** Each person's due-total for the period fixed when it was closed, by person id, two decimals;
   *  a person absent was added since and has 0.00. Null while it is open. */
  closedPeople: Record<string, string> | null;
  /** Whether the period is soft-closed: its figures are fixed (closedTotal, closedPeople) as when it
   *  was soft-closed, but claims due by a day in it can still be added and changed. */
  softClosed: boolean;
  /** Each person's carried figure for the period fixed when it was closed or soft-closed, by person
   *  id, two decimals; a person absent was added since and has 0.00. Null while it is open. */
  closedCarried: Record<string, string> | null;
  /** The most OPEN or PENDING claims a person may have due by a day in the period; null for no cap. */
  cap: number | null;
  /** Each person's opening balance for the period, by person id, two decimals; a person absent has
   *  none. It adds to their carried figure while the period is open (and is fixed into it on close). */
  openings: Record<string, string>;
  /** Whether a steward has locked the period: it cannot then be reopened. */
  locked: boolean;
}

/** A period as typed: a blank from-date takes the sheet's today. */
export interface PeriodInput {
  name: string;
  from: string;
  to: string;
  /** A whole number of at least 1, or blank for no cap. */
  cap: string;
}

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/periods`;
}

/** Every period on a sheet, by from-date. */
export function listPeriods(sheet: string): Promise<Period[]> {
  return getJson<Period[]>(base(sheet));
}

/** Add a period; answers every period as it now is. Refused (409) for a name in use or an overlap,
 *  (400) for a cap that is not a whole number of at least 1. */
export function addPeriod(sheet: string, input: PeriodInput): Promise<Period[]> {
  return postJson<Period[]>(base(sheet), input);
}

/** Generate one period per calendar month from the from-date's month to the to-date's month (a
 *  blank from-date takes the sheet's today), each named yyyy-mm; a month whose name is in use or whose
 *  days overlap a period is left out. Answers how many were made and every period as it now is.
 *  Refused (400) when the to-date is before the from-date. */
export function generatePeriods(sheet: string, input: { from: string; to: string }): Promise<{ made: number; periods: Period[] }> {
  return postJson<{ made: number; periods: Period[] }>(`${base(sheet)}/generate`, input);
}

/** Generate the twelve monthly periods of fiscal year FY<year> (from the sheet's fiscal year start
 *  month of that year), exactly as a generate does. Answers how many were made and every period as
 *  it now is. Refused (400) when the year is not yyyy. */
export function generateFiscalYear(sheet: string, year: string): Promise<{ made: number; periods: Period[] }> {
  return postJson<{ made: number; periods: Period[] }>(`${base(sheet)}/generate-fy`, { year });
}

/** Roll fiscal year FY<year> over (a steward only): makes the next fiscal year's twelve periods
 *  exactly as a fiscal year generate does, and adds each person's open figure at the end of the old
 *  year's last period to their opening balance for the new year's first period. Answers how many
 *  periods were made and every period as it now is. Refused when the year is not yyyy (400), by
 *  anyone but a steward (403), and for a year with no periods (409). */
export function rolloverYear(sheet: string, year: string): Promise<{ made: number; periods: Period[] }> {
  return postJson<{ made: number; periods: Period[] }>(`${base(sheet)}/rollover`, { year });
}

/** Undo the sheet's last rollover: removes the periods it generated and takes back the opening
 *  balances it set. Answers every period as it now is. Refused (403) for anyone but the steward who
 *  made it, and (409) on a later sheet-today, when already undone or none was made, or when a claim
 *  belongs to a period it generated. */
export function undoRollover(sheet: string): Promise<Period[]> {
  return postJson<Period[]>(`${base(sheet)}/rollover/undo`, {});
}

/** Generate the four calendar quarters of a year as periods named <yyyy>-Q1 to <yyyy>-Q4, each as an
 *  add would make it; a quarter whose name is in use or whose days overlap a period is left out.
 *  Answers how many were made and every period as it now is. Refused (400) when the year is not yyyy. */
export function generateQuarters(sheet: string, year: string): Promise<{ made: number; periods: Period[] }> {
  return postJson<{ made: number; periods: Period[] }>(`${base(sheet)}/generate-quarters`, { year });
}

/** Paste opening balances as lines of name,period,amount; answers how many lines went through and
 *  every period as it now is. Refused (400) as a whole when any line fails. */
export function importOpenings(sheet: string, text: string): Promise<{ set: number; periods: Period[] }> {
  return postJson<{ set: number; periods: Period[] }>(`/api/sheets/${encodeURIComponent(sheet)}/openings`, { text });
}

/** Close a period, fixing its due-total; answers every period as it now is. Refused (409) when it
 *  is already closed. */
export function closePeriod(sheet: string, id: number): Promise<Period[]> {
  return postJson<Period[]>(`${base(sheet)}/${id}/close`, {});
}

/** Soft-close an open period (by a role allowed to close), fixing its figures while its claims stay
 *  open to change; answers every period as it now is. Refused (403) for a role that may not close,
 *  (409) when it is already closed or soft-closed. */
export function softClosePeriod(sheet: string, id: number): Promise<Period[]> {
  return postJson<Period[]>(`${base(sheet)}/${id}/soft-close`, {});
}

/** Reopen a closed or soft-closed period (by a role the sheet's permissions allow: a steward by default), making its
 *  due-total live again; answers every period as it now is. Refused (403) for any other role, (409)
 *  when it is not closed. */
export function reopenPeriod(sheet: string, id: number): Promise<Period[]> {
  return postJson<Period[]>(`${base(sheet)}/${id}/reopen`, {});
}

/** Lock or unlock a period (a steward only); answers every period as it now is. Refused (403) for
 *  any other role, (409) when it is already locked (or, to unlock, not locked). */
export function lockPeriod(sheet: string, id: number, lock: boolean): Promise<Period[]> {
  return postJson<Period[]>(`${base(sheet)}/${id}/${lock ? 'lock' : 'unlock'}`, {});
}

/** The period whose dates contain a date, or undefined for none (periods never overlap). A claim
 *  belongs to the period containing its due-by. */
export function periodOf(periods: Period[], date: string): Period | undefined {
  return periods.find((p) => p.from <= date && date <= p.to);
}

/** A person's due-total for a period in cents: for a closed or soft-closed period, the figure fixed for them when
 *  it was closed (0 for someone added since); else the due figures now (live ones at least the floor)
 *  of their claims due by a day in it that counted by the status they had at the end of its last day (a
 *  claim with no figure adds nothing). */
export function personPeriodDueCents(period: Period, person: Person, rates: Rates, floor: DatedValue[], late: Late): number {
  if (period.closedPeople !== null) {
    const fixed = period.closedPeople[String(person.id)];
    return fixed === undefined ? 0 : cents(fixed);
  }
  // Each claim due by a day in the period, with the status it had at the end of the period's last day; a
  // claim not yet added then is left out. The live rules apply to that status, except that a hold
  // (or a retirement reached) leaves out only a claim still open now: once settled or voided, a hold no longer hides it.
  const now = new Map<number, Claim>();
  const dated: Claim[] = [];
  for (const c of person.claims) {
    if (c.dueBy < period.from || c.dueBy > period.to) continue;
    const status = statusAt(c, period.to);
    if (status === null) continue;
    now.set(c.id, c);
    dated.push({ ...c, status });
  }
  let sum = 0;
  for (const then of dated) {
    const c = now.get(then.id)!;
    const holds = isOpen(c) ? person.holds : [];
    const retiredFrom = isOpen(c) ? person.retiredFrom : null;
    if (!counts(then) || liveClaims({ ...person, holds, retiredFrom, claims: [{ ...then, held: isOpen(c) && c.held }] }, late.today).length === 0) continue;
    // the figure counted is the claim's due as shown now
    sum += claimDueCents(c, rates, person.grades, floor, late) ?? 0;
  }
  return sum;
}

/** A person's carried figure for a period in cents: for a closed or soft-closed period, the figure
 *  fixed for them when it was closed (0 for someone added since); else the due figures now (live ones at least the floor)
 *  of their counting claims that belong to a period ending before this one starts and were still OPEN
 *  or PENDING at the end of this period's last day, by the status log, under the same live rules as the
 *  period figures (a claim with no figure adds nothing), plus their opening balance for the period. */
export function personPeriodCarriedCents(period: Period, periods: Period[], person: Person, rates: Rates, floor: DatedValue[], late: Late): number {
  if (period.closedCarried != null) {
    const fixed = period.closedCarried[String(person.id)];
    return fixed === undefined ? 0 : cents(fixed);
  }
  const earlier = periods.filter((q) => q.to < period.from);
  const opening = period.openings?.[String(person.id)];
  let sum = opening === undefined ? 0 : cents(opening);
  for (const c of person.claims) {
    if (!earlier.some((q) => q.from <= c.dueBy && c.dueBy <= q.to)) continue;
    const status = statusAt(c, period.to);
    if (status !== 'OPEN' && status !== 'PENDING') continue;
    const then = { ...c, status };
    const holds = isOpen(c) ? person.holds : [];
    const retiredFrom = isOpen(c) ? person.retiredFrom : null;
    if (!counts(then) || liveClaims({ ...person, holds, retiredFrom, claims: [{ ...then, held: isOpen(c) && c.held }] }, late.today).length === 0) continue;
    sum += claimDueCents(c, rates, person.grades, floor, late) ?? 0;
  }
  return sum;
}

/** The status a claim had at the end of a day, as its status log records it (each line dated the
 *  sheet's today when the change was made): the last line dated on or before the day; null when the
 *  claim had not been added by then. A claim with no log (made before logs were kept) has its status now. */
export function statusAt(c: Claim, day: string): ClaimStatus | null {
  if (c.log.length === 0) return c.status;
  let status: ClaimStatus | null = null;
  for (const line of c.log) {
    const m = /^(\S+) by .* on (\d{4}-\d{2}-\d{2}) due=/.exec(line);
    if (m && m[2] <= day) status = m[1] as ClaimStatus;
  }
  return status;
}

/** How many claims belong to a period: those due by a day in it, VOID and DELETED claims left out. */
export function periodClaimsCount(period: Period, people: Person[]): number {
  return people.reduce((n, p) => n + p.claims.filter((c) =>
    c.dueBy >= period.from && c.dueBy <= period.to && c.status !== 'VOID' && c.status !== 'DELETED').length, 0);
}

/** A period's due-total in cents: the sum of everyone's due-total for it. */
export function periodDueCents(period: Period, people: Person[], rates: Rates, floor: DatedValue[], late: Late): number {
  return people.reduce((sum, p) => sum + personPeriodDueCents(period, p, rates, floor, late), 0);
}

/** A person's classic due-total for a period in cents: for a closed or soft-closed period, the figure
 *  fixed for them when it was closed (0 for someone added since); else the due figures now (live ones
 *  at least the floor) of their claims due by a day in it that count by their status now (OPEN,
 *  SETTLED, PENDING) and are live on the sheet's today (a claim with no figure adds nothing). */
export function classicPersonPeriodDueCents(period: Period, person: Person, rates: Rates, floor: DatedValue[], late: Late): number {
  if (period.closedPeople !== null) {
    const fixed = period.closedPeople[String(person.id)];
    return fixed === undefined ? 0 : cents(fixed);
  }
  return liveClaims(person, late.today)
    .filter((c) => c.dueBy >= period.from && c.dueBy <= period.to && counts(c))
    .reduce((sum, c) => sum + (claimDueCents(c, rates, person.grades, floor, late) ?? 0), 0);
}

/** A period's classic due-total in cents: the sum of everyone's classic due-total for it. */
export function classicPeriodDueCents(period: Period, people: Person[], rates: Rates, floor: DatedValue[], late: Late): number {
  return people.reduce((sum, p) => sum + classicPersonPeriodDueCents(period, p, rates, floor, late), 0);
}
