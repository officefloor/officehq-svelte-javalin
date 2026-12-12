// The active sheet's holidays (yyyy-mm-dd), each on the list once. A claim's due-by, fixed by the
// server when the claim is created, is moved past the holidays on the sheet then.
// Loaded with the sheet's people (people.svelte.ts).
import { getJson, postJson } from '../api/http';

export const holidays = $state({ sheet: '', list: [] as string[] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/holidays`;
}

export function fetchHolidays(sheet: string): Promise<string[]> {
  return getJson<string[]>(base(sheet));
}

/** Add a holiday; rejects when refused (the date is already on the list). */
export async function addHoliday(date: string): Promise<void> {
  const sheet = holidays.sheet;
  const added = (await postJson<{ date: string }>(base(sheet), { date })).date;
  if (holidays.sheet === sheet && !holidays.list.includes(added)) holidays.list.push(added);
}
