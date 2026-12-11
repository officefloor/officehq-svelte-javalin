import { getJson, postJson } from './http';

/** A void reason on the sheet, and how many VOID claims were voided with it. */
export interface VoidReason {
  reason: string;
  voided: number;
}

function base(sheetId: string): string {
  return `/api/sheets/${encodeURIComponent(sheetId)}/void-reasons`;
}

/** The sheet's void reasons, in the order they were added. */
export function listVoidReasons(sheetId: string): Promise<VoidReason[]> {
  return getJson<VoidReason[]>(base(sheetId));
}

/** Add a void reason; refused when blank or already on the list. Answers the reason added. */
export function addVoidReason(sheetId: string, reason: string): Promise<VoidReason> {
  return postJson<VoidReason>(base(sheetId), { reason });
}
