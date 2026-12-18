import { getJson } from './http';

/** The sheet's audit lines as the file holds them, newest first; with a name, only those about that person. */
export function getAuditLines(sheet: string, name: string): Promise<string[]> {
  const q = name.trim() ? `?name=${encodeURIComponent(name.trim())}` : '';
  return getJson<string[]>(`/api/sheets/${encodeURIComponent(sheet)}/audit${q}`);
}
