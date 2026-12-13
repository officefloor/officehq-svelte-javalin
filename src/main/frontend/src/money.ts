// Money on screen: amounts travel as decimal strings ("10.00") and are summed in whole cents so
// totals never pick up floating-point error.

/** An amount string as whole cents (a leading minus makes it negative). */
export function cents(amount: string): number {
  const text = amount.trim();
  const negative = text.startsWith('-');
  const [whole, frac = ''] = (negative ? text.slice(1) : text).split('.');
  const value = Number(whole) * 100 + Number((frac + '00').slice(0, 2));
  return negative ? -value : value;
}

/** Whole cents shown with two decimals, a dot and no grouping. */
export function formatCents(total: number): string {
  const size = Math.abs(total);
  return `${total < 0 ? '-' : ''}${Math.floor(size / 100)}.${String(size % 100).padStart(2, '0')}`;
}

/** Whether a typed amount is a number of 0.00 or more with up to two decimals. */
export function validAmount(text: string): boolean {
  return /^\d+(\.\d{1,2})?$/.test(text.trim());
}

/** Whether a typed claim amount is a number with up to two decimals, negative for a correction. */
export function validClaimAmount(text: string): boolean {
  return /^-?\d+(\.\d{1,2})?$/.test(text.trim());
}

/** Whether a typed rate is a percent of 0.00 or more with up to two decimals. */
export function validRate(text: string): boolean {
  return /^\d{1,5}(\.\d{1,2})?$/.test(text.trim());
}

/** How a half cent rounds: up, or to the even cent. */
export type Rounding = 'half-up' | 'half-even';

/**
 * Whole cents times a percent (given as a two-decimal string, "12.50"), divided by 100, rounded
 * to whole cents, half to even by default (1.025 becomes 1.02, 1.035 becomes 1.04) or half up
 * (1.025 becomes 1.03); a negative amount rounds like its size. Worked in BigInt so no float error
 * creeps in.
 */
export function dueCents(amountCents: number, rate: string, rounding: Rounding = 'half-even'): number {
  // a negative amount (a correction) rounds as its size does, then takes its sign back
  if (amountCents < 0) return -dueCents(-amountCents, rate, rounding);
  const product = BigInt(amountCents) * BigInt(cents(rate)); // cents x hundredths of a percent
  const whole = product / 10000n;
  const rest = product % 10000n;
  const up = rest > 5000n || (rest === 5000n && (rounding === 'half-up' || whole % 2n === 1n));
  return Number(up ? whole + 1n : whole);
}
