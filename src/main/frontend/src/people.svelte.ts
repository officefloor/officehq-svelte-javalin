// The people on the loaded sheet, in the order they were added, each with their claims newest
// first. Replaced whenever a sheet is loaded (re-read from the store) and updated in place by the
// person and claim forms.
//
//   import { people } from './people.svelte';
//   people.list   // Person[]

export type Grade = 'A' | 'B' | 'C';
/** A claim; `amount` is a decimal string with two decimals ("10.00"), `date` is yyyy-MM-dd. */
export type Claim = { id: number; personId: number; amount: string; date: string; note: string };
export type Person = { id: number; name: string; grade: Grade; claims: Claim[] };

export const people = $state({ list: [] as Person[] });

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

/** The sum of a person's claims, in cents. */
export function claimedCents(p: Person): number {
  return p.claims.reduce((sum, c) => sum + cents(c.amount), 0);
}
