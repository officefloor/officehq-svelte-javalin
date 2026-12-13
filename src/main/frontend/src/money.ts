// Money on screen: amounts travel as decimal strings ("10.00") and are summed in whole cents so
// totals never pick up floating-point error.

/** An amount string as whole cents. */
export function cents(amount: string): number {
  const [whole, frac = ''] = amount.trim().split('.');
  return Number(whole) * 100 + Number((frac + '00').slice(0, 2));
}

/** Whole cents shown with two decimals, a dot and no grouping. */
export function formatCents(total: number): string {
  return `${Math.floor(total / 100)}.${String(total % 100).padStart(2, '0')}`;
}

/** Whether a typed amount is a number of 0.00 or more with up to two decimals. */
export function validAmount(text: string): boolean {
  return /^\d+(\.\d{1,2})?$/.test(text.trim());
}

/** Whether a typed rate is a percent of 0.00 or more with up to two decimals. */
export function validRate(text: string): boolean {
  return /^\d{1,5}(\.\d{1,2})?$/.test(text.trim());
}

/**
 * Whole cents times a percent (given as a two-decimal string, "12.50"), divided by 100, rounded
 * half to even to whole cents (1.025 becomes 1.02, 1.035 becomes 1.04). Worked in BigInt so no
 * float error creeps in.
 */
export function dueCents(amountCents: number, rate: string): number {
  const product = BigInt(amountCents) * BigInt(cents(rate)); // cents x hundredths of a percent
  const whole = product / 10000n;
  const rest = product % 10000n;
  const up = rest > 5000n || (rest === 5000n && whole % 2n === 1n);
  return Number(up ? whole + 1n : whole);
}
