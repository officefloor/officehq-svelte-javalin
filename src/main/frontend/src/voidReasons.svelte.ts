// The active sheet's void reasons: while the list is not empty, a claim is voided only with a reason
// chosen from it, which the claim keeps.
import { getJson, postJson } from './api/http';

export const voidReasons = $state<{ list: string[] }>({ list: [] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/void-reasons`;
}

export async function loadVoidReasons(sheet: string): Promise<void> {
  voidReasons.list = await getJson<string[]>(base(sheet));
}

export function clearVoidReasons(): void {
  voidReasons.list = [];
}

/** Add a void reason (trimmed); a blank one, or one already on the list, is refused. */
export async function addVoidReason(sheet: string, reason: string): Promise<void> {
  const value = reason.trim();
  if (!value) throw new Error('Enter the void reason.');
  if (voidReasons.list.includes(value)) throw new Error(`${value} is already on the list of void reasons.`);
  voidReasons.list = await postJson<string[]>(base(sheet), { reason: value });
}
