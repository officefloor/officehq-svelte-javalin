import { getJson, postJson } from './http';

/** The ids of the people the signed-in user watches on the sheet. */
export function listWatches(sheetId: string): Promise<number[]> {
  return getJson<number[]>(`/api/sheets/${encodeURIComponent(sheetId)}/watches`);
}

/** Start (`on` true) or stop watching the person as the signed-in user. */
export function setWatch(sheetId: string, personId: number, on: boolean): Promise<{ personId: number; watched: boolean }> {
  return postJson(`/api/sheets/${encodeURIComponent(sheetId)}/people/${personId}/watch`, { on });
}
