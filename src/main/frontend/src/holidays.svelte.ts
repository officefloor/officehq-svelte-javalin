// The active sheet's holidays: a claim's due-by, fixed when the claim is created, is moved past any
// holiday on the sheet then, to the next day that is not a holiday.
import { getJson, postJson } from './api/http';

export const holidays = $state<{ list: string[] }>({ list: [] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/holidays`;
}

export async function loadHolidays(sheet: string): Promise<void> {
  holidays.list = await getJson<string[]>(base(sheet));
}

export function clearHolidays(): void {
  holidays.list = [];
}

/** Add a holiday (YYYY-MM-DD); a date already on the list is refused. */
export async function addHoliday(sheet: string, date: string): Promise<void> {
  const value = date.trim();
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value)) throw new Error("Enter the holiday's date as YYYY-MM-DD.");
  if (holidays.list.includes(value)) throw new Error(`${value} is already on the list of holidays.`);
  holidays.list = await postJson<string[]>(base(sheet), { date: value });
}
