import { postJson } from './http';

export interface Claim {
  id: number;
  personId: number;
  /** Two decimals, e.g. "10.00". */
  amount: string;
  /** YYYY-MM-DD */
  date: string;
  note: string;
}

/** A claim as typed: a blank date takes the sheet's today. */
export interface ClaimInput {
  amount: string;
  date: string;
  note: string;
}

function sheetBase(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}`;
}

export function addClaim(sheet: string, personId: number, input: ClaimInput): Promise<Claim> {
  return postJson<Claim>(`${sheetBase(sheet)}/people/${personId}/claims`, input);
}

export function updateClaim(sheet: string, id: number, input: ClaimInput): Promise<Claim> {
  return postJson<Claim>(`${sheetBase(sheet)}/claims/${id}`, input);
}

/** An amount of 0.00 or more with up to two decimals. */
export const AMOUNT = /^\d+(\.\d{1,2})?$/;

/** An amount in whole cents. */
export function cents(amount: string): number {
  const [whole, frac = ''] = amount.split('.');
  return Number(whole) * 100 + Number(frac.padEnd(2, '0'));
}

/** Whole cents shown with two decimals. */
export function money(c: number): string {
  return `${Math.floor(c / 100)}.${String(c % 100).padStart(2, '0')}`;
}

/** The sum of claims' amounts, in cents. */
export function claimedCents(claims: Claim[]): number {
  return claims.reduce((sum, c) => sum + cents(c.amount), 0);
}
