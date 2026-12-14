// The active sheet's void reasons: while the list is not empty, voiding a claim needs a reason
// chosen from it (the server checks it). Re-read whenever a sheet is loaded.
import { getJson, postJson } from './api/http';

export type VoidReason = { reason: string };

export const voidReasons = $state<{ sheet: string | null; list: VoidReason[] }>({ sheet: null, list: [] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/void-reasons`;
}

/** A reason as the store keeps it: trimmed, inner runs of white space made one space. */
export function normaliseReason(reason: string): string {
  return reason.trim().replace(/\s+/g, ' ');
}

export async function loadVoidReasons(sheet: string): Promise<void> {
  voidReasons.sheet = sheet;
  voidReasons.list = [];
  const list = await getJson<VoidReason[]>(base(sheet));
  if (voidReasons.sheet === sheet) voidReasons.list = list;
}

/** Adds a reason to the sheet's list; a blank one, or one already on the list, is refused. */
export async function addVoidReason(sheet: string, reason: string): Promise<void> {
  const r = await postJson<VoidReason>(base(sheet), { reason });
  if (voidReasons.sheet === sheet) voidReasons.list = [...voidReasons.list, r];
}
