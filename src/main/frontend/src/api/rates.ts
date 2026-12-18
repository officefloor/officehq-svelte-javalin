import { getJson, postJson } from './http';
import { cents, money } from './claims';
import type { Grade } from './people';

/** A grade's rate: a percent with two decimals, e.g. "12.50". */
export interface Rate {
  grade: Grade;
  pct: string;
}

/** Each grade's rate percent; a grade missing has no rate. */
export type Rates = Partial<Record<Grade, string>>;

/** A percent of 0.00 or more with up to two decimals. */
export const PCT = /^\d{1,5}(\.\d{1,2})?$/;

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/rates`;
}

function byGrade(list: Rate[]): Rates {
  return Object.fromEntries(list.map((r) => [r.grade, r.pct]));
}

/** Every grade's rate on a sheet. */
export async function listRates(sheet: string): Promise<Rates> {
  return byGrade(await getJson<Rate[]>(base(sheet)));
}

/** Set a grade's rate; answers every grade's rate as it now is. */
export async function setRate(sheet: string, grade: Grade, pct: string): Promise<Rates> {
  return byGrade(await postJson<Rate[]>(base(sheet), { grade, pct }));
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
