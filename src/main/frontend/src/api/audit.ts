import { getJson } from './http';

/** The sheet's audit lines as the file holds them, newest first; with a name, only that person's. */
export function listAudit(sheetId: string, name: string): Promise<string[]> {
  const q = name.trim() === '' ? '' : `?name=${encodeURIComponent(name)}`;
  return getJson<string[]>(`/api/sheets/${encodeURIComponent(sheetId)}/audit${q}`);
}
