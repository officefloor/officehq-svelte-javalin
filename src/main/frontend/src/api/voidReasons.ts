import { getJson, postJson } from './http';

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/void-reasons`;
}

/** The sheet's void reasons, in the order they were added. */
export function getVoidReasons(sheet: string): Promise<string[]> {
  return getJson<string[]>(base(sheet));
}

/** Add a void reason (trimmed); answers the list as it now is. A blank or repeated one is refused. */
export function addVoidReason(sheet: string, reason: string): Promise<string[]> {
  return postJson<string[]>(base(sheet), { reason });
}
