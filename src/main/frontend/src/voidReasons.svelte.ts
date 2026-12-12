// The void reasons of the active sheet, in the order they were added, each with the count of VOID
// claims voided with it. Shared reactive state.
import { getJson, postJson } from './api/http';
import { session } from './session.svelte';

export type VoidReason = { reason: string; count: number };

export const voidReasons = $state({ sheet: '', list: [] as VoidReason[] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/void-reasons`;
}

/** Re-read the void reasons of `sheet` from the store. A reply for a sheet no longer active is dropped. */
export async function loadVoidReasons(sheet: string): Promise<void> {
  if (voidReasons.sheet !== sheet) {
    voidReasons.sheet = sheet;
    voidReasons.list = [];
  }
  if (!sheet) return;
  const list = await getJson<VoidReason[]>(base(sheet));
  if (session.sheet === sheet) voidReasons.list = list;
}

/** Adds `reason` to the sheet's list; the store refuses a blank one or one already on the list. */
export async function addVoidReason(reason: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<VoidReason>(base(sheet), { reason }, session.user);
  if (session.sheet === sheet && !voidReasons.list.some((x) => x.reason === r.reason)) {
    voidReasons.list = [...voidReasons.list, r];
  }
}
