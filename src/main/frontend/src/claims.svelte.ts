// The claims on the active sheet, newest first. Shared reactive state.
import { getJson, postJson } from './api/http';
import { session } from './session.svelte';

/** A claim; `number` is given when it is opened (none for a draft; a voided claim keeps the one it had, never reused); `amount` is the stored amount with two decimals, `date` is yyyy-mm-dd; `due` is the due fixed when it was settled (null while it is live); `openedBy` is the user who opened it (null if it was never opened; kept when it is voided), who cannot settle it; `stated` is whether its person's last statement bound it, to `statedDue` (null when that figure was n/a). */
export type ClaimStatus = 'DRAFT' | 'OPEN' | 'SETTLED' | 'VOID';
export type Claim = { id: number; personId: number; amount: string; date: string; note: string; status: ClaimStatus; number: number | null; due: string | null; openedBy: string | null; stated: boolean; statedDue: string | null };
export type ClaimAction = 'open' | 'settle' | 'void';
export type ClaimInput = { amount: string; date: string; note: string };

export const claims = $state({ sheet: '', list: [] as Claim[] });

/** An amount as entered: 0.00 or more, with up to two decimals. */
export const AMOUNT = /^\d+(\.\d{1,2})?$/;

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}`;
}

/** Re-read the claims of `sheet` from the store. A reply for a sheet no longer active is dropped. */
export async function loadClaims(sheet: string): Promise<void> {
  if (claims.sheet !== sheet) {
    claims.sheet = sheet;
    claims.list = [];
  }
  if (!sheet) return;
  const list = await getJson<Claim[]>(`${base(sheet)}/claims`);
  if (session.sheet === sheet) claims.list = list;
}

export async function addClaim(personId: number, input: ClaimInput): Promise<Claim> {
  const sheet = session.sheet;
  const c = await postJson<Claim>(`${base(sheet)}/people/${personId}/claims`, input, session.user);
  if (session.sheet === sheet && !claims.list.some((x) => x.id === c.id)) claims.list.unshift(c);
  return c;
}

export async function updateClaim(id: number, input: ClaimInput): Promise<Claim> {
  const sheet = session.sheet;
  const c = await postJson<Claim>(`${base(sheet)}/claims/${id}`, input, session.user);
  if (session.sheet === sheet) claims.list = claims.list.map((x) => (x.id === c.id ? c : x));
  return c;
}

/** Opens, settles or voids a claim; the store refuses a change its status does not allow. */
export async function changeClaimStatus(id: number, action: ClaimAction): Promise<Claim> {
  const sheet = session.sheet;
  const c = await postJson<Claim>(`${base(sheet)}/claims/${id}/${action}`, {}, session.user);
  if (session.sheet === sheet) claims.list = claims.list.map((x) => (x.id === c.id ? c : x));
  return c;
}

/** Only OPEN and SETTLED claims count toward the totals. */
export function counts(c: Claim): boolean {
  return c.status === 'OPEN' || c.status === 'SETTLED';
}

/** The claims of one person, newest first. */
export function claimsOf(personId: number): Claim[] {
  return claims.list.filter((c) => c.personId === personId);
}

/** The amounts of the claims that count (OPEN and SETTLED) added up exactly (in cents), shown with two decimals. */
export function sumAmounts(list: Claim[]): string {
  let cents = 0n;
  for (const c of list.filter(counts)) {
    const [whole, frac = ''] = c.amount.split('.');
    cents += BigInt(whole) * 100n + BigInt((frac + '00').slice(0, 2));
  }
  const frac = (cents % 100n).toString().padStart(2, '0');
  return `${cents / 100n}.${frac}`;
}
