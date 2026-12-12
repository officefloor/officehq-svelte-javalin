// The rate for each grade on the active sheet, and the dues it gives. Shared reactive state.
import { getJson, postJson } from './api/http';
import { session } from './session.svelte';
import type { Grade } from './people.svelte';
import type { Claim } from './claims.svelte';

/** A grade's rate: `pct` is a percent with two decimals. */
export type Rate = { grade: Grade; pct: string };

export const rates = $state({ sheet: '', list: [] as Rate[] });

/** A rate as entered: a percent, 0.00 or more, with up to two decimals. */
export const PCT = /^\d{1,4}(\.\d{1,2})?$/;

/** Shown for a due or rate that cannot be worked out (a grade with no rate). */
export const NA = 'n/a';

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/rates`;
}

/** Re-read the rates of `sheet` from the store. A reply for a sheet no longer active is dropped. */
export async function loadRates(sheet: string): Promise<void> {
  if (rates.sheet !== sheet) {
    rates.sheet = sheet;
    rates.list = [];
  }
  if (!sheet) return;
  const list = await getJson<Rate[]>(base(sheet));
  if (session.sheet === sheet) rates.list = list;
}

export async function setRate(grade: Grade, pct: string): Promise<Rate> {
  const sheet = session.sheet;
  const r = await postJson<Rate>(base(sheet), { grade, pct }, session.user);
  if (session.sheet === sheet) rates.list = [...rates.list.filter((x) => x.grade !== r.grade), r];
  return r;
}

/** The rate of `grade`, or undefined when it has none. */
export function rateOf(grade: Grade): string | undefined {
  return rates.list.find((r) => r.grade === grade)?.pct;
}

/** A two-decimal value as a whole number of hundredths. */
export function hundredths(value: string): bigint {
  const [whole, frac = ''] = value.split('.');
  return BigInt(whole) * 100n + BigInt((frac + '00').slice(0, 2));
}

/** A whole number of hundredths shown with two decimals. */
export function showHundredths(n: bigint): string {
  const sign = n < 0n ? '-' : '';
  const a = n < 0n ? -n : n;
  return `${sign}${a / 100n}.${(a % 100n).toString().padStart(2, '0')}`;
}

/** amount × pct / 100 in cents, rounded half up (away from zero); null when there is no rate. */
export function dueCents(amount: string, pct: string | undefined): bigint | null {
  if (pct === undefined) return null;
  const x = hundredths(amount) * hundredths(pct); // cents × 10000
  const neg = x < 0n;
  const a = neg ? -x : x;
  const r = (a + 5000n) / 10000n;
  return neg ? -r : r;
}

/** A claim's due: the one fixed when it was settled, otherwise worked out from its grade's rate now. */
export function claimDueCents(c: Claim, pct: string | undefined): bigint | null {
  return c.due !== null ? hundredths(c.due) : dueCents(c.amount, pct);
}

export function showDue(cents: bigint | null): string {
  return cents === null ? NA : showHundredths(cents);
}
