// The active sheet's holidays (YYYY-MM-DD), in date order. A claim's due-by counts business days, which
// skip them (the server works it out); adding one re-fixes the due-by of the claims still running past it.
import { getJson, postJson } from './api/http';
import { session } from './session.svelte';
import { loadPeople } from './people.svelte';
import { loadClaims } from './claims.svelte';

export const holidays = $state<{ sheet: string | null; list: string[] }>({
  sheet: null,
  list: [],
});

/** Re-read the holidays of `sheet` from the store; a reply for a sheet no longer active is dropped. */
export async function loadHolidays(sheet: string): Promise<void> {
  if (holidays.sheet !== sheet) {
    holidays.sheet = sheet;
    holidays.list = [];
  }
  const list = await getJson<string[]>(`/api/sheets/${encodeURIComponent(sheet)}/holidays`);
  if (session.sheet === sheet) {
    holidays.sheet = sheet;
    holidays.list = list;
  }
}

/** Add `date` to the sheet's holidays; a date already on the list is refused. The sheet's people and claims
 *  are re-read, since due-bys, overdue states and figures move with the holidays. */
export async function addHoliday(date: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ date: string }>('/api/holidays', { sheet, user: session.user, date });
  if (holidays.sheet !== sheet) return;
  holidays.list = [...holidays.list.filter((d) => d !== r.date), r.date].sort();
  if (sheet) await Promise.all([loadPeople(sheet), loadClaims(sheet)]);
}
