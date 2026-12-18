import { getJson, postJson } from './http';

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/holidays`;
}

/** The sheet's holidays (YYYY-MM-DD), in date order. */
export function getHolidays(sheet: string): Promise<string[]> {
  return getJson<string[]>(base(sheet));
}

/** Add a holiday; answers the holidays as they now are. A date already on the list is refused. */
export function addHoliday(sheet: string, date: string): Promise<string[]> {
  return postJson<string[]>(base(sheet), { date });
}
