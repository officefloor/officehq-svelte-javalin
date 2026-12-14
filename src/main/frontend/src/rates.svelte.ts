// The active sheet's rate for each grade, a percent with two decimals. Re-read from the store
// whenever a sheet is loaded. A claim's due is its amount times its grade's rate, divided by 100,
// rounded half up to two decimals; a grade with no rate makes its due n/a (null here).
import { getJson, putJson } from './api/http';
import { cents, money, type Claim } from './claims.svelte';
import type { Grade } from './people.svelte';

export type Rate = { grade: Grade; rate: string };

export const rates = $state<{ sheet: string | null; list: Rate[] }>({ sheet: null, list: [] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/rates`;
}

/** A rate as entered: a percent 0.00 or more, with up to two decimals. */
export function validRate(text: string): boolean {
  return /^\d{1,5}(\.\d{1,2})?$/.test(text.trim());
}

export function rateOf(grade: Grade): string | null {
  return rates.list.find((r) => r.grade === grade)?.rate ?? null;
}

/** Cents times a grade's rate, divided by 100, rounded half up to whole cents; null with no rate. */
export function dueCents(amountCents: number, grade: Grade): number | null {
  const rate = rateOf(grade);
  if (rate === null) return null;
  const product = BigInt(amountCents) * BigInt(cents(rate)); // cents x hundredths of a percent
  return Number((product + 5000n) / 10000n);
}

/**
 * A claim's due: the figure fixed when it was settled, otherwise live at its grade's current rate
 * (also for a claim settled while its grade had no rate, which had no figure to fix).
 */
export function claimDueCents(c: Claim, grade: Grade): number | null {
  if (c.settledDue !== null) return cents(c.settledDue);
  return dueCents(cents(c.amount), grade);
}

/** Due cents as shown: two decimals, or n/a. */
export function dueText(c: number | null): string {
  return c === null ? 'n/a' : money(c);
}

export async function loadRates(sheet: string): Promise<void> {
  rates.sheet = sheet;
  rates.list = [];
  const list = await getJson<Rate[]>(base(sheet));
  if (rates.sheet === sheet) rates.list = list;
}

export async function setRate(sheet: string, grade: Grade, rate: string): Promise<void> {
  const r = await putJson<Rate>(base(sheet), { grade, rate });
  if (rates.sheet !== sheet) return;
  const i = rates.list.findIndex((x) => x.grade === r.grade);
  if (i >= 0) rates.list[i] = r;
  else rates.list.push(r);
}
