import { getJson, postJson } from './http';
import type { Grade } from './people';

export interface Rate {
  grade: Grade;
  /** A percent with two decimals, e.g. "12.50". */
  pct: string;
}

function base(sheetId: string): string {
  return `/api/sheets/${encodeURIComponent(sheetId)}/rates`;
}

/** The rates set on the sheet, one per grade that has one. */
export function listRates(sheetId: string): Promise<Rate[]> {
  return getJson<Rate[]>(base(sheetId));
}

/** Set a grade's rate, replacing the one it had. */
export function setRate(sheetId: string, input: Rate): Promise<Rate> {
  return postJson<Rate>(base(sheetId), input);
}

/** A percent of 0.00 or more with at most two decimals. */
export function isPct(text: string): boolean {
  return /^\d{1,7}(\.\d{1,2})?$/.test(text.trim());
}

/**
 * `cents` times a percent (given in hundredths, so 12.50% is 1250), divided by 100, in whole cents
 * rounded half up (away from zero). Exact: worked in integers.
 */
export function applyRate(cents: number, pctHundredths: number): number {
  const product = BigInt(cents) * BigInt(pctHundredths);
  return Number((product + 5000n) / 10000n);
}
