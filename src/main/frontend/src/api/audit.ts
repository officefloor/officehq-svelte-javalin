import { getJson } from './http';

/** The sheet's audit lines as the file holds them, newest first; with a name, only that person's, then
 *  theirs on each of the sheet's descendants (sheets by id), then on the sheet they came from. */
export function listAudit(sheetId: string, name: string): Promise<string[]> {
  const q = name.trim() === '' ? '' : `?name=${encodeURIComponent(name)}`;
  return getJson<string[]>(`/api/sheets/${encodeURIComponent(sheetId)}/audit${q}`);
}

/** The audit lines about one claim as the file holds them, newest first. */
export function claimTimeline(sheetId: string, claimId: number): Promise<string[]> {
  return getJson<string[]>(
    `/api/sheets/${encodeURIComponent(sheetId)}/claims/${claimId}/timeline`,
  );
}

/** The sheet's activity: one line `<user> <EVENT> <count>` per user and event, sorted by user then event. */
export function listActivity(sheetId: string): Promise<string[]> {
  return getJson<string[]>(`/api/sheets/${encodeURIComponent(sheetId)}/activity`);
}
