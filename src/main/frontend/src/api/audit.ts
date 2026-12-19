import { getJson } from './http';

/** The sheet's audit lines as the file holds them, newest first; with a name, only those about that person. */
export function getAuditLines(sheet: string, name: string): Promise<string[]> {
  const q = name.trim() ? `?name=${encodeURIComponent(name.trim())}` : '';
  return getJson<string[]>(`/api/sheets/${encodeURIComponent(sheet)}/audit${q}`);
}

/** The sheet's audit lines about a claim as the file holds them, newest first. */
export function getClaimTimeline(sheet: string, claimId: number): Promise<string[]> {
  return getJson<string[]>(`/api/sheets/${encodeURIComponent(sheet)}/claims/${claimId}/timeline`);
}

/** The sheet's activity: one line `<user> <EVENT> <count>` per user and event, sorted by user then event. */
export function getActivity(sheet: string): Promise<string[]> {
  return getJson<string[]>(`/api/sheets/${encodeURIComponent(sheet)}/activity`);
}
