// The holidays of the active sheet (yyyy-mm-dd), earliest first. Shared reactive state.
import { getJson, postJson } from './api/http';
import { session } from './session.svelte';

export const holidays = $state({ sheet: '', list: [] as string[] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/holidays`;
}

/** Re-read the holidays of `sheet` from the store. A reply for a sheet no longer active is dropped. */
export async function loadHolidays(sheet: string): Promise<void> {
  if (holidays.sheet !== sheet) {
    holidays.sheet = sheet;
    holidays.list = [];
  }
  if (!sheet) return;
  const list = await getJson<string[]>(base(sheet));
  if (session.sheet === sheet) holidays.list = list;
}

/** Adds `date` to the sheet's holidays; the store refuses a date already on the list. */
export async function addHoliday(date: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ date: string }>(base(sheet), { date }, session.user);
  if (session.sheet === sheet && !holidays.list.includes(r.date)) {
    holidays.list = [...holidays.list, r.date].sort();
  }
}
