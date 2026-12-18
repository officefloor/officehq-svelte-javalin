import { getJson, postJson } from './http';
import { counts } from './claims';
import { claimDueCents, type Rates } from './rates';
import type { Person } from './people';

/** A period on a sheet: a name unique on the sheet, and a from and to date, both inclusive. */
export interface Period {
  id: number;
  name: string;
  /** YYYY-MM-DD */
  from: string;
  /** YYYY-MM-DD */
  to: string;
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

/** The period whose dates contain a date, or undefined for none (periods never overlap). */
export function periodOf(periods: Period[], date: string): Period | undefined {
  return periods.find((p) => p.from <= date && date <= p.to);
}

/** A period's due-total in cents: the due figures of the counting claims dated in it (a claim with
 *  no figure adds nothing). */
export function periodDueCents(period: Period, people: Person[], rates: Rates): number {
  let sum = 0;
  for (const p of people) {
    for (const c of p.claims) {
      if (!counts(c) || c.date < period.from || c.date > period.to) continue;
      sum += claimDueCents(c, rates, p.grade) ?? 0;
    }
  }
  return sum;
}
