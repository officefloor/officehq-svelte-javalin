import { getJson, postJson } from './http';
import { cents, money } from './claims';
import type { Grade } from './people';

/** A grade's rate: a percent with two decimals, e.g. "12.50", from a date on (null: from the
 *  beginning of time). */
export interface Rate {
  grade: Grade;
  pct: string;
  /** YYYY-MM-DD, or null for a rate that applies from the beginning of time. */
  from: string | null;
}

/** Every rate on a sheet, by grade then from-date (the one with none first). */
export type Rates = Rate[];

/** A YYYY-MM-DD date. */
export const DATE = /^\d{4}-\d{2}-\d{2}$/;

/** A percent of 0.00 or more with up to two decimals. */
export const PCT = /^\d{1,5}(\.\d{1,2})?$/;

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/rates`;
}

/** Every rate on a sheet. */
export function listRates(sheet: string): Promise<Rates> {
  return getJson<Rate[]>(base(sheet));
}

/** Set a grade's rate from a date (null: from the beginning of time), replacing the one that grade
 *  and from-date had; answers every rate as it now is. */
export function setRate(sheet: string, grade: Grade, pct: string, from: string | null): Promise<Rates> {
  return postJson<Rate[]>(base(sheet), { grade, pct, from });
}

/** The grade's rate percent in force on a date: the one with the latest from-date on or before it,
 *  a rate with no from-date applying from the beginning of time; undefined when none applies. */
export function rateOn(rates: Rates, grade: Grade, date: string): string | undefined {
  let best: Rate | undefined;
  for (const r of rates) {
    if (r.grade !== grade || (r.from !== null && r.from > date)) continue;
    if (best === undefined || (best.from ?? '') < (r.from ?? '')) best = r;
  }
  return best?.pct;
}

/** An amount in cents times a rate, divided by 100, in cents rounded half up; null with no rate. */
export function dueCents(amountCents: number, pct: string | undefined): number | null {
  if (pct === undefined) return null;
  // cents × hundredths of a percent = 1/10000 of a cent; BigInt keeps it exact.
  const scaled = BigInt(amountCents) * BigInt(cents(pct));
  return Number((scaled + 5000n) / 10000n);
}

/** Cents shown with two decimals, or n/a for none. */
export function dueText(c: number | null): string {
  return c === null ? 'n/a' : money(c);
}
