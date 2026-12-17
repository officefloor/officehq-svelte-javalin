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
