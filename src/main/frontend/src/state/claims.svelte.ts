// The claims on the active sheet, newest first. Loaded with the sheet's people (people.svelte.ts).
import { getJson, postJson } from '../api/http';

export interface Claim {
  id: number;
  personId: number;
  amount: string; // two decimals, e.g. "10.50"
  date: string; // yyyy-mm-dd
  note: string;
}

export const claims = $state({ sheet: '', list: [] as Claim[] });

/** An amount the server accepts: 0 or more, up to two decimals. */
export const AMOUNT = /^(\d+(\.\d{1,2})?|\.\d{1,2})$/;

export function fetchClaims(sheet: string): Promise<Claim[]> {
  return getJson<Claim[]>(`/api/sheets/${encodeURIComponent(sheet)}/claims`);
}

/** Amounts in whole cents, so sums carry no floating-point drift. */
export function cents(amount: string): number {
  const [whole, frac = ''] = amount.split('.');
  return Number(whole || '0') * 100 + Number((frac + '00').slice(0, 2));
}

export function money(totalCents: number): string {
  return `${Math.floor(totalCents / 100)}.${String(totalCents % 100).padStart(2, '0')}`;
}

export function claimsOf(personId: number): Claim[] {
  return claims.list.filter((c) => c.personId === personId);
}

export function claimedBy(personId: number): string {
  return money(claimsOf(personId).reduce((sum, c) => sum + cents(c.amount), 0));
}

export function claimedTotal(): string {
  return money(claims.list.reduce((sum, c) => sum + cents(c.amount), 0));
}

export interface ClaimInput {
  amount: string;
  date: string;
  note: string;
}

export async function addClaim(personId: number, input: ClaimInput): Promise<void> {
  const sheet = claims.sheet;
  const added = await postJson<Claim>(
    `/api/sheets/${encodeURIComponent(sheet)}/people/${personId}/claims`,
    input,
  );
  if (claims.sheet === sheet) claims.list.unshift(added);
}

export async function updateClaim(id: number, input: ClaimInput): Promise<void> {
  const sheet = claims.sheet;
  const saved = await postJson<Claim>(`/api/sheets/${encodeURIComponent(sheet)}/claims/${id}`, input);
  if (claims.sheet !== sheet) return;
  const i = claims.list.findIndex((c) => c.id === id);
  if (i >= 0) claims.list[i] = saved;
}
