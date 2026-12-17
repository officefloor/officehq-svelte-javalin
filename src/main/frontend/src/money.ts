// Amounts travel as strings with two decimals ("10.25"); sums are done in whole cents so they
// never pick up floating-point error.

/** An amount the user may type: a number of 0.00 or more with up to two decimals. */
export const AMOUNT = /^\d+(\.\d{1,2})?$/;

/** Whole cents of an amount string with up to two decimals. */
export function cents(amount: string): number {
  const [whole, frac = ''] = amount.trim().split('.');
  return Number(whole) * 100 + Number((frac + '00').slice(0, 2));
}

/** Whole cents shown with two decimals. */
export function formatCents(total: number): string {
  const whole = Math.floor(total / 100);
  const frac = String(total % 100).padStart(2, '0');
  return `${whole}.${frac}`;
}

/** A rate the user may type: a percent from 0.00 to 100.00 with up to two decimals. */
export const PERCENT = /^\d{1,3}(\.\d{1,2})?$/;

/**
 * Whole cents due on `amountCents` at `pct` (a percent string with up to two decimals): the amount
 * times the rate divided by 100, rounded half to even to whole cents. Done in BigInt so large amounts
 * stay exact.
 */
export function dueCents(amountCents: number, pct: string): number {
  const basisPoints = BigInt(cents(pct)); // the percent in hundredths
  const product = BigInt(amountCents) * basisPoints; // in 1/10000 of a cent
  const whole = product / 10000n;
  const rest = product % 10000n;
  const up = rest > 5000n || (rest === 5000n && whole % 2n === 1n);
  return Number(up ? whole + 1n : whole);
}
