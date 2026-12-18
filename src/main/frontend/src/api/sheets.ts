import { postJson } from './http';

export interface Sheet {
  id: string;
  /** The sheet's today (YYYY-MM-DD): the date every date-dependent decision on the sheet uses. */
  today: string;
  /** Whether the sheet is archived: it stays visible and refuses every change. */
  archived: boolean;
  /** The number of the sheet's last settle batch (a bulk settle that settled at least one claim); 0 when none. */
  lastSettleBatch: number;
}

/** Load a sheet by id; an id never used before starts an empty sheet. */
export function loadSheet(id: string): Promise<Sheet> {
  return postJson<Sheet>(`/api/sheets/${encodeURIComponent(id)}/load`, {});
}

/** Load a sheet as it stood at the end of a date ('' for as it stands now). */
export function loadSheetAsOf(id: string, asOf: string): Promise<Sheet> {
  return postJson<Sheet>(`/api/sheets/${encodeURIComponent(id)}/load`, {}, { 'X-As-Of': asOf });
}

/** Archive a sheet (a steward only). */
export function archiveSheet(id: string): Promise<Sheet> {
  return postJson<Sheet>(`/api/sheets/${encodeURIComponent(id)}/archive`, {});
}

/** Change a sheet's today. */
export function setSheetToday(id: string, today: string): Promise<Sheet> {
  return postJson<Sheet>(`/api/sheets/${encodeURIComponent(id)}/today`, { today });
}
