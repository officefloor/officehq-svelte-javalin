// The active sheet's rate for each grade: a percent with two decimals, travelling as text.
// A grade with no rate is absent from `byGrade`.
import { getJson, postJson } from './api/http';
import { session } from './session.svelte';
import type { Grade } from './people.svelte';

export type Rate = { grade: Grade; pct: string };

export const rates = $state<{ sheet: string | null; byGrade: Partial<Record<Grade, string>> }>({
  sheet: null,
  byGrade: {},
});

/** A rate the form accepts: 0.00 or more, up to two decimals. */
export const PCT = /^\d{1,5}(\.\d{1,2})?$/;

/** Shown in place of a due that has no rate to work from. */
export const NA = 'n/a';

/** A two-decimal number as text, in hundredths (so arithmetic is exact). */
function hundredths(text: string): number {
  const [whole, frac = ''] = text.split('.');
  return Number(whole) * 100 + Number(frac.padEnd(2, '0'));
}

/**
 * The due on `amountCents` at `grade`'s rate, in cents: amount × rate / 100, rounded half up
 * (away from zero) to two decimals; null when the grade has no rate.
 */
export function dueCents(amountCents: number, grade: Grade): number | null {
  const pct = rates.byGrade[grade];
  if (pct === undefined) return null;
  // cents × hundredths-of-a-percent / 10000 = cents; all integers stay well within 2^53.
  return Math.floor((amountCents * hundredths(pct) + 5000) / 10000);
}

/** Re-read the rates of `sheet` from the store; a reply for a sheet no longer active is dropped. */
export async function loadRates(sheet: string): Promise<void> {
  if (rates.sheet !== sheet) {
    rates.sheet = sheet;
    rates.byGrade = {};
  }
  const list = await getJson<Rate[]>(`/api/sheets/${encodeURIComponent(sheet)}/rates`);
  if (session.sheet === sheet) {
    rates.sheet = sheet;
    rates.byGrade = Object.fromEntries(list.map((r) => [r.grade, r.pct]));
  }
}

export async function setRate(grade: Grade, pct: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<Rate>('/api/rates', { sheet, user: session.user, grade, pct });
  if (rates.sheet === sheet) rates.byGrade[r.grade] = r.pct;
}
