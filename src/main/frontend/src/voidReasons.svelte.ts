// The active sheet's void reasons, in the order they were added, each with how many of the sheet's VOID
// claims were voided with it. While the list is not empty, a claim is voided only with one of them.
import { getJson, postJson } from './api/http';
import { session } from './session.svelte';

export type VoidReason = { reason: string; count: number };

export const voidReasons = $state<{ sheet: string | null; list: VoidReason[] }>({
  sheet: null,
  list: [],
});

/** Re-read the void reasons of `sheet` from the store; a reply for a sheet no longer active is dropped. */
export async function loadVoidReasons(sheet: string): Promise<void> {
  if (voidReasons.sheet !== sheet) {
    voidReasons.sheet = sheet;
    voidReasons.list = [];
  }
  const list = await getJson<VoidReason[]>(`/api/sheets/${encodeURIComponent(sheet)}/void-reasons`);
  if (session.sheet === sheet) {
    voidReasons.sheet = sheet;
    voidReasons.list = list;
  }
}

/** Add `reason` to the sheet's void reasons; a blank one or one already on the list is refused. */
export async function addVoidReason(reason: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ reason: string }>('/api/void-reasons', { sheet, user: session.user, reason });
  if (voidReasons.sheet !== sheet || voidReasons.list.some((v) => v.reason === r.reason)) return;
  voidReasons.list = [...voidReasons.list, { reason: r.reason, count: 0 }];
}

/** Count one more VOID claim voided with `reason`. */
export function countVoided(reason: string): void {
  const v = voidReasons.list.find((x) => x.reason === reason);
  if (v) v.count += 1;
}
