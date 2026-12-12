import { getJson, postJson } from './http';
import type { Grade } from './people';

export interface Rate {
  grade: Grade;
  /** A percent with two decimals, e.g. "12.50". */
  pct: string;
  /** The date (YYYY-MM-DD) the rate is in force from; null: from the beginning of time. */
  from: string | null;
  /** The date (YYYY-MM-DD) the rate is in force through; null: until the next one. */
  to: string | null;
  /** How many versions the rate has; `pct` and `to` are the newest one's, the one in force. */
  version: number;
  /**
   * The ids of the sheet's claims the rate does not apply to: a rate saved with a from-date on or
   * after the sheet's today is forward-only, applying only to claims added after it was saved.
   * Empty for a rate that applies to every claim.
   */
  exempt: number[];
}

/** What the rate form sends: a blank `from` means no from-date, a blank `to` no to-date. */
export interface RateInput {
  grade: Grade;
  pct: string;
  from: string;
  to: string;
}

function base(sheetId: string): string {
  return `/api/sheets/${encodeURIComponent(sheetId)}/rates`;
}

/** The rates set on the sheet, by grade, then from-date (the one with none first). */
export function listRates(sheetId: string): Promise<Rate[]> {
  return getJson<Rate[]>(base(sheetId));
}

/**
 * The rates of the sheet's ancestors, nearest first: the parent's, then its parent's, up to three
 * levels up. Empty when the sheet has no parent.
 */
export function listInheritedRates(sheetId: string): Promise<Rate[][]> {
  return getJson<Rate[][]>(`${base(sheetId)}/inherited`);
}

/** Set a grade's rate from a from-date: a new version of the one it had for that grade and from-date, if any. */
export function setRate(sheetId: string, input: RateInput): Promise<Rate> {
  return postJson<Rate>(base(sheetId), input);
}

/** What withdrawing a rate answers: the version that applies again, or null when the rate is gone. */
export interface RateWithdrawn {
  grade: Grade;
  from: string | null;
  rate: Rate | null;
}

/** Withdraw a rate's newest version (a steward only); `from` null for the rate with no from-date. */
export function withdrawRate(sheetId: string, grade: Grade, from: string | null): Promise<RateWithdrawn> {
  return postJson<RateWithdrawn>(`${base(sheetId)}/withdraw`, { grade, from });
}

/** What a candidate rate would do: how many claims' dues would differ, and the sum of the differences. */
export interface RatePreview {
  count: number;
  /** New due minus current due over those claims, two decimals, negative when lower. */
  diff: string;
}

/** Preview a candidate rate for a grade on every date; nothing is saved. */
export function previewRate(sheetId: string, grade: Grade, pct: string): Promise<RatePreview> {
  return postJson<RatePreview>(`${base(sheetId)}/preview`, { grade, pct });
}

/** A percent of 0.00 or more with at most two decimals. */
export function isPct(text: string): boolean {
  return /^\d{1,7}(\.\d{1,2})?$/.test(text.trim());
}

/**
 * `cents` times a percent (given in hundredths, so 12.50% is 1250), divided by 100, in whole cents
 * rounded half to even (1.025 becomes 1.02, 1.035 becomes 1.04), or half up when `halfUp` (1.025
 * becomes 1.03). Exact: worked in integers.
 */
export function applyRate(cents: number, pctHundredths: number, halfUp = false): number {
  // both roundings are symmetric about zero: round the magnitude, then restore the sign
  if (cents < 0) return -applyRate(-cents, pctHundredths, halfUp);
  const product = BigInt(cents) * BigInt(pctHundredths);
  const quotient = product / 10000n;
  const remainder = product % 10000n;
  if (remainder > 5000n || (remainder === 5000n && (halfUp || quotient % 2n === 1n))) return Number(quotient + 1n);
  return Number(quotient);
}

/**
 * The rate of `grade` in force on `date` (YYYY-MM-DD): the one with the latest from-date on or
 * before it, a rate with no from-date applying from the beginning of time. Undefined when none
 * applies, or when that rate's to-date is before `date` (it has ended and no later one is in force).
 * With a `claimId`, only the rates that apply to that claim are looked at (a forward-only rate does
 * not apply to the claims it exempts); without one, every rate is, as the rate in force is shown.
 */
export function rateOn(rates: Rate[], grade: Grade, date: string, claimId?: number): Rate | undefined {
  // see rateIn for the rate a sheet takes from its ancestors
  let best: Rate | undefined;
  for (const r of rates) {
    if (r.grade !== grade || (r.from !== null && r.from > date)) continue;
    if (claimId !== undefined && r.exempt.includes(claimId)) continue;
    if (best === undefined || (best.from ?? '') < (r.from ?? '')) best = r;
  }
  if (best !== undefined && best.to !== null && best.to < date) return undefined;
  return best;
}

/**
 * The rate of `grade` in force on `date` for a sheet whose own rates are `levels[0]` and whose
 * ancestors' are the rest, nearest first: the sheet's own when one is in force then, else the
 * nearest ancestor's. Undefined when none is. `claimId` as for rateOn.
 */
export function rateIn(levels: Rate[][], grade: Grade, date: string, claimId?: number): Rate | undefined {
  for (const rates of levels) {
    const rate = rateOn(rates, grade, date, claimId);
    if (rate !== undefined) return rate;
  }
  return undefined;
}

/** What a rate import answers: how many rates were set, and each as set, in order. */
export interface ImportedRates {
  set: number;
  rates: Rate[];
}

/**
 * Paste lines of grade,rate,from,to (from and to may be absent or blank): every line is checked by
 * the rate form's rules first, and if any fails nothing is set; otherwise each is set in order.
 */
export function importRates(sheetId: string, text: string): Promise<ImportedRates> {
  return postJson<ImportedRates>(`${base(sheetId)}/import`, { text });
}
