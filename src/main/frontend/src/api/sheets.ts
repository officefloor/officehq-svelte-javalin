import { postJson } from './http';

export interface Sheet {
  id: string;
  /** The sheet's today (YYYY-MM-DD): the date every date-dependent decision on the sheet uses. */
  today: string;
}

/** Load a sheet by id; an id never used before starts an empty sheet. */
export function loadSheet(id: string): Promise<Sheet> {
  return postJson<Sheet>(`/api/sheets/${encodeURIComponent(id)}/load`, {});
}

/** Change a sheet's today. */
export function setSheetToday(id: string, today: string): Promise<Sheet> {
  return postJson<Sheet>(`/api/sheets/${encodeURIComponent(id)}/today`, { today });
}
