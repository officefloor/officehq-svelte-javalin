// The active sheet's rates for each grade, a percent with two decimals, each from a date (or, with
// no from-date, from the beginning of time). Re-read from the store whenever a sheet is loaded. A
// claim's due is its amount times its grade's rate in force on the claim's date (the latest
// from-date on or before it), divided by 100, rounded half to even to two decimals; with no rate in
// force on that date its due is n/a (null here).
import { getJson, putJson } from './api/http';
import { cents, money, type Claim } from './claims.svelte';
import type { Grade } from './people.svelte';
import { floorCents } from './settings.svelte';

/** `from` is yyyy-mm-dd, or null for a rate that applies from the beginning of time. */
export type Rate = { grade: Grade; rate: string; from: string | null };

export const rates = $state<{ sheet: string | null; list: Rate[] }>({ sheet: null, list: [] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/rates`;
}

/** A rate as entered: a percent 0.00 or more, with up to two decimals. */
export function validRate(text: string): boolean {
  return /^\d{1,5}(\.\d{1,2})?$/.test(text.trim());
}

/** A grade's rates, undated first, then by from-date. */
export function ratesOf(grade: Grade): Rate[] {
  return rates.list
    .filter((r) => r.grade === grade)
    .sort((a, b) => (a.from ?? '').localeCompare(b.from ?? ''));
}

/** The grade's rate in force on a date (yyyy-mm-dd): the latest from-date on or before it; null with none. */
export function rateOn(grade: Grade, date: string): string | null {
  let found: Rate | null = null;
  for (const r of ratesOf(grade)) {
    if (r.from === null || r.from <= date) found = r;
  }
  return found?.rate ?? null;
}

/** Cents times a grade's rate in force on a date, divided by 100, rounded half to even to whole cents; null with no rate. */
export function dueCents(amountCents: number, grade: Grade, date: string): number | null {
  const rate = rateOn(grade, date);
  if (rate === null) return null;
  const product = BigInt(amountCents) * BigInt(cents(rate)); // cents x hundredths of a percent
  let q = product / 10000n;
  const r = product % 10000n;
  if (r > 5000n || (r === 5000n && q % 2n === 1n)) q += 1n;
  return Number(q);
}

/**
 * A claim's due: the figure fixed when it was settled, otherwise the figure its person's last
 * statement bound it to, otherwise live at its grade's rate in force
 * on the claim's date (also for a claim settled with no rate, which had no figure to fix), raised to
 * the sheet's floor. A live due of n/a stays n/a.
 */
export function claimDueCents(c: Claim, grade: Grade): number | null {
  if (c.settledDue !== null) return cents(c.settledDue);
  if (c.statedDue !== null) return cents(c.statedDue);
  const live = dueCents(cents(c.amount), grade, c.date);
  return live === null ? null : Math.max(live, floorCents());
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

/** Sets a grade's rate from a date (blank: from the beginning of time), replacing one with that from-date. */
export async function setRate(sheet: string, grade: Grade, rate: string, from: string): Promise<void> {
  const r = await putJson<Rate>(base(sheet), { grade, rate, from });
  if (rates.sheet !== sheet) return;
  const i = rates.list.findIndex((x) => x.grade === r.grade && x.from === r.from);
  if (i >= 0) rates.list[i] = r;
  else rates.list.push(r);
}
