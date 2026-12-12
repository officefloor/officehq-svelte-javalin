// The active sheet's holidays (yyyy-mm-dd), each on the list once. A claim's due-by, fixed by the
// server when the claim is created, is moved past the holidays on the sheet then; adding a holiday
// re-fixes the due-by of every claim not SETTLED or VOID whose due-by is on or after it.
// Loaded with the sheet's people (people.svelte.ts).
import { getJson, postJson } from '../api/http';
import { claims, fetchClaims } from './claims.svelte';

export const holidays = $state({ sheet: '', list: [] as string[] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/holidays`;
}

export function fetchHolidays(sheet: string): Promise<string[]> {
  return getJson<string[]>(base(sheet));
}

/** Add a holiday, then re-read the claims (their due-by may have moved); rejects when refused
 *  (the date is already on the list). */
export async function addHoliday(date: string): Promise<void> {
  const sheet = holidays.sheet;
  const added = (await postJson<{ date: string }>(base(sheet), { date })).date;
  if (holidays.sheet === sheet && !holidays.list.includes(added)) holidays.list.push(added);
  const claimList = await fetchClaims(sheet);
  if (claims.sheet === sheet) claims.list = claimList;
}
