// The active sheet's claim shares: a claim may be shared with other people of the sheet, each holder
// holding a share (two decimals, more than 0.00) of it. A holder's part (worked out by the server) is
// the claim's amount times their share divided by 100, times the rate of the holder's own grade in
// force on the claim's date divided by 100, rounded like the claim (0.00 when their grade has no rate);
// a settled claim keeps its parts as frozen. The claim's own person counts the due less the parts. Read with the people (see `loadPeople`).
import { getJson, postJson } from './api/http';

/** One holder's share of a claim, in the order shared. */
export type Share = { claimId: number; personId: number; share: string };

export const shares = $state<{ list: Share[] }>({ list: [] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}`;
}

/** Re-read the sheet's shares from the store. */
export async function fetchShares(sheet: string): Promise<Share[]> {
  return getJson<Share[]>(`${base(sheet)}/shares`);
}

const SHARE = /^(\d{1,3}(\.\d{1,2})?|\.\d{1,2})$/;

/** Share a claim with a person of the sheet; the server refuses the claim's own person, a person
 *  already holding a share, shares adding up to more than 100.00, and a SETTLED, VOID or DELETED claim. */
export async function shareClaim(sheet: string, claimId: number, personId: number | null, share: string): Promise<void> {
  const s = share.trim();
  if (personId === null) throw new Error('Choose the person to share the claim with.');
  if (!s) throw new Error('Enter the share.');
  if (!SHARE.test(s)) throw new Error('Enter the share with up to two decimals.');
  shares.list = await postJson<Share[]>(`${base(sheet)}/claims/${claimId}/shares`, { personId, share: s });
}

/** The claim's shares, in the order shared. */
export function sharesOf(claimId: number): Share[] {
  return shares.list.filter((s) => s.claimId === claimId);
}
