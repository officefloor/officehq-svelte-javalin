// The active sheet's void reasons, in the order added, each with the count of VOID claims voided
// with it. While the list is not empty, voiding a claim needs a reason chosen from it.
// Loaded with the sheet's people (people.svelte.ts).
import { getJson, postJson } from '../api/http';

export interface VoidReason {
  reason: string;
  count: number;
}

export const voidReasons = $state({ sheet: '', list: [] as VoidReason[] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/void-reasons`;
}

export function fetchVoidReasons(sheet: string): Promise<VoidReason[]> {
  return getJson<VoidReason[]>(base(sheet));
}

/** Add a void reason; rejects when refused (blank, or already on the list). */
export async function addVoidReason(reason: string): Promise<void> {
  const sheet = voidReasons.sheet;
  const added = await postJson<VoidReason>(base(sheet), { reason });
  if (voidReasons.sheet === sheet && !voidReasons.list.some((r) => r.reason === added.reason))
    voidReasons.list.push(added);
}

/** Re-read the reasons and their counts (after a claim was voided with one). */
export async function refreshVoidReasons(): Promise<void> {
  const sheet = voidReasons.sheet;
  const list = await fetchVoidReasons(sheet);
  if (voidReasons.sheet === sheet) voidReasons.list = list;
}
