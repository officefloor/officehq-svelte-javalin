// Amounts travel as strings with two decimals ("10.25"); sums are done in whole cents so they
// never pick up floating-point error.

/** An amount the user may type: a number of 0.00 or more with up to two decimals. */
export const AMOUNT = /^\d+(\.\d{1,2})?$/;

/** An amount the claim form takes: a number with up to two decimals, below zero for a correction. */
export const SIGNED_AMOUNT = /^-?\d+(\.\d{1,2})?$/;

/** Whole cents of an amount string with up to two decimals (it may be below zero). */
export function cents(amount: string): number {
  const text = amount.trim();
  const negative = text.startsWith('-');
  const [whole, frac = ''] = (negative ? text.slice(1) : text).split('.');
  const value = Number(whole) * 100 + Number((frac + '00').slice(0, 2));
  return negative ? -value : value;
}

/** Whole cents shown with two decimals (a minus sign in front when below zero). */
export function formatCents(total: number): string {
  const size = Math.abs(total);
  const whole = Math.floor(size / 100);
  const frac = String(size % 100).padStart(2, '0');
  return `${total < 0 ? '-' : ''}${whole}.${frac}`;
}

/** A grade's rate the user may type: a percent of 0.00 or more (up to eight whole digits) with up to two decimals. */
export const RATE = /^\d{1,8}(\.\d{1,2})?$/;

/** A rate the user may type: a percent from 0.00 to 100.00 with up to two decimals. */
export const PERCENT = /^\d{1,3}(\.\d{1,2})?$/;

/**
 * Whole cents due on `amountCents` at `pct` (a percent string with up to two decimals): the amount
 * times the rate divided by 100, rounded to whole cents: half up (away from zero) when `halfUp`,
 * otherwise half to even. Done in BigInt so large amounts stay exact.
 */
export function dueCents(amountCents: number, pct: string, halfUp = false): number {
  if (amountCents < 0) return -dueCents(-amountCents, pct, halfUp); // both modes are symmetric about zero
  const basisPoints = BigInt(cents(pct)); // the percent in hundredths
  const product = BigInt(amountCents) * basisPoints; // in 1/10000 of a cent
  const whole = product / 10000n;
  const rest = product % 10000n;
  const up = rest > 5000n || (rest === 5000n && (halfUp || whole % 2n === 1n));
  return Number(up ? whole + 1n : whole);
}

/**
 * A holder's part (whole cents) of a shared claim's figure `dueCents` at `share` (a percent string with
 * two decimals): the figure times the share divided by 100, rounded half to even.
 */
export function sharePart(figureCents: number, share: string): number {
  return dueCents(figureCents, share);
}

/**
 * A holder's part (whole cents) of an unsettled shared claim: the claim's amount `amountCents` times
 * `share` divided by 100, times `pct` (the rate of the holder's own grade) divided by 100, rounded once
 * like the claim: half up (away from zero) when `halfUp`, otherwise half to even.
 */
export function holderPartCents(amountCents: number, share: string, pct: string, halfUp = false): number {
  if (amountCents < 0) return -holderPartCents(-amountCents, share, pct, halfUp);
  const product = BigInt(amountCents) * BigInt(cents(share)) * BigInt(cents(pct)); // in 1/10^8 of a cent
  const whole = product / 100000000n;
  const rest = product % 100000000n;
  const up = rest > 50000000n || (rest === 50000000n && (halfUp || whole % 2n === 1n));
  return Number(up ? whole + 1n : whole);
}
