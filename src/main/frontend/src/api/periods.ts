import { getJson, postJson } from './http';
import { cents, counts } from './claims';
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
  /** Whether the period is closed: no claim dated in it can then change. */
  closed: boolean;
  /** The due-total fixed when the period was closed, two decimals; null while it is open. */
  closedTotal: string | null;
  /** Each person's due-total for the period fixed when it was closed, by person id, two decimals;
   *  a person absent was added since and has 0.00. Null while it is open. */
  closedPeople: Record<string, string> | null;
}

/** A period as typed: a blank from-date takes the sheet's today. */
export interface PeriodInput {
  name: string;
  from: string;
  to: string;
}

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/periods`;
}

/** Every period on a sheet, by from-date. */
export function listPeriods(sheet: string): Promise<Period[]> {
  return getJson<Period[]>(base(sheet));
}

/** Add a period; answers every period as it now is. Refused (409) for a name in use or an overlap. */
export function addPeriod(sheet: string, input: PeriodInput): Promise<Period[]> {
  return postJson<Period[]>(base(sheet), input);
}

/** Close a period, fixing its due-total; answers every period as it now is. Refused (409) when it
 *  is already closed. */
export function closePeriod(sheet: string, id: number): Promise<Period[]> {
  return postJson<Period[]>(`${base(sheet)}/${id}/close`, {});
}

/** Reopen a closed period (a steward only), making its due-total live again; answers every period
 *  as it now is. Refused (403) for anyone but a steward, (409) when it is not closed. */
export function reopenPeriod(sheet: string, id: number): Promise<Period[]> {
  return postJson<Period[]>(`${base(sheet)}/${id}/reopen`, {});
}

/** The period whose dates contain a date, or undefined for none (periods never overlap). */
export function periodOf(periods: Period[], date: string): Period | undefined {
  return periods.find((p) => p.from <= date && date <= p.to);
}

/** A person's due-total for a period in cents: for a closed period, the figure fixed for them when
 *  it was closed (0 for someone added since); else the due figures (live ones at least the floor)
 *  of their counting claims dated in it (a claim with no figure adds nothing). */
export function personPeriodDueCents(period: Period, person: Person, rates: Rates, floor: DatedValue[], late: Late): number {
  if (period.closedPeople !== null) {
    const fixed = period.closedPeople[String(person.id)];
    return fixed === undefined ? 0 : cents(fixed);
  }
  let sum = 0;
  for (const c of liveClaims(person, late.today)) {
    if (!counts(c) || c.date < period.from || c.date > period.to) continue;
    sum += claimDueCents(c, rates, person.grades, floor, late) ?? 0;
  }
  return sum;
}

/** A period's due-total in cents: the sum of everyone's due-total for it. */
export function periodDueCents(period: Period, people: Person[], rates: Rates, floor: DatedValue[], late: Late): number {
  return people.reduce((sum, p) => sum + personPeriodDueCents(period, p, rates, floor, late), 0);
}
