// The active sheet's holidays: dates a claim's due-by, fixed when the claim is created, skips
// as it counts business days (the server applies it). Re-read whenever a sheet is loaded.
import { getJson, postJson } from './api/http';

export type Holiday = { date: string };

export const holidays = $state<{ sheet: string | null; list: Holiday[] }>({ sheet: null, list: [] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/holidays`;
}

export async function loadHolidays(sheet: string): Promise<void> {
  holidays.sheet = sheet;
  holidays.list = [];
  const list = await getJson<Holiday[]>(base(sheet));
  if (holidays.sheet === sheet) holidays.list = list;
}

/** Adds a date to the sheet's holidays; a date already on the list is refused. */
export async function addHoliday(sheet: string, date: string): Promise<void> {
  const h = await postJson<Holiday>(base(sheet), { date });
  if (holidays.sheet === sheet) {
    holidays.list = [...holidays.list, h].sort((a, b) => a.date.localeCompare(b.date));
  }
}
