// The people on the loaded sheet, in the order they were added, each with their claims newest
// first. Replaced whenever a sheet is loaded (re-read from the store) and updated in place by the
// person and claim forms. `rates` is the sheet's rate per grade (a percent with two decimals,
// "12.50"); a grade with no rate is absent.
//
//   import { people } from './people.svelte';
//   people.list    // Person[]
//   people.rates   // Partial<Record<Grade, string>>

export type Grade = 'A' | 'B' | 'C';
/** A claim's status: DRAFT -> OPEN -> SETTLED, and DRAFT or OPEN -> VOID. */
export type ClaimStatus = 'DRAFT' | 'OPEN' | 'SETTLED' | 'VOID';
/**
 * A claim; `amount` is a decimal string with two decimals ("10.00"), `date` is yyyy-MM-dd, and
 * `number` is its number on the sheet, given when opened (null for a draft or a voided claim).
 */
export type Claim = {
  id: number;
  personId: number;
  amount: string;
  date: string;
  note: string;
  status: ClaimStatus;
  number: number | null;
};
export type Person = { id: number; name: string; grade: Grade; claims: Claim[] };

export const people = $state({ list: [] as Person[], rates: {} as Partial<Record<Grade, string>> });

/** An amount as typed: a number with up to two decimals, 0.00 or more. */
export const AMOUNT = /^\d+(\.\d{1,2})?$/;

/** A two-decimal amount string in whole cents, so sums are exact. */
export function cents(amount: string): number {
  const [whole, frac = ''] = amount.trim().split('.');
  return Number(whole) * 100 + Number((frac + '00').slice(0, 2));
}

/** Whole cents shown with two decimals ("13.50"). */
export function money(c: number): string {
  return `${Math.floor(c / 100)}.${String(c % 100).padStart(2, '0')}`;
}

/** Whether a claim counts toward claimed and the totals: only OPEN and SETTLED ones do. */
export function counts(c: Claim): boolean {
  return c.status === 'OPEN' || c.status === 'SETTLED';
}

/** The sum of a person's counted claims (OPEN or SETTLED), in cents. */
export function claimedCents(p: Person): number {
  return p.claims.reduce((sum, c) => sum + (counts(c) ? cents(c.amount) : 0), 0);
}

/** `amountCents` times a two-decimal percent, divided by 100, in cents rounded half up. */
function applyRate(amountCents: number, pct: string): number {
  return Math.floor((amountCents * cents(pct) + 5000) / 10000);
}

/** A claim's due for a grade, in cents, or null when the grade has no rate. */
export function dueCents(amount: string, grade: Grade): number | null {
  const pct = people.rates[grade];
  return pct === undefined ? null : applyRate(cents(amount), pct);
}

/** A person's due-total: their claimed times their grade's rate, in cents; null with no rate. */
export function personDueCents(p: Person): number | null {
  const pct = people.rates[p.grade];
  return pct === undefined ? null : applyRate(claimedCents(p), pct);
}

/** Cents shown with two decimals, or n/a when there is no value. */
export function moneyOrNa(c: number | null): string {
  return c === null ? 'n/a' : money(c);
}
