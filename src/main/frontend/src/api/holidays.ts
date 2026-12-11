import { getJson, postJson } from './http';

function base(sheetId: string): string {
  return `/api/sheets/${encodeURIComponent(sheetId)}/holidays`;
}

/** The sheet's holidays (YYYY-MM-DD), earliest first. */
export function listHolidays(sheetId: string): Promise<string[]> {
  return getJson<string[]>(base(sheetId));
}

/** Add a holiday; refused when the date is already on the list. Answers the date added. */
export async function addHoliday(sheetId: string, date: string): Promise<string> {
  return (await postJson<{ date: string }>(base(sheetId), { date })).date;
}
