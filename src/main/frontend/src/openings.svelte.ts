// The active sheet's opening balances: each person's amount, pasted as lines of name,period,amount,
// added to their carried figure for that period. Re-read from the store whenever a sheet is loaded.
import { getJson, postJson } from './api/http';

/** A person's opening balance for a period: the sum of the amounts pasted for them (two decimals). */
export type Opening = { personId: number; periodId: number; amount: string };

export const openings = $state<{ sheet: string | null; list: Opening[] }>({ sheet: null, list: [] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/openings`;
}

export async function loadOpenings(sheet: string): Promise<void> {
  openings.sheet = sheet;
  openings.list = [];
  const list = await getJson<Opening[]>(base(sheet));
  if (openings.sheet === sheet) openings.list = list;
}

/** A person's opening balance for a period, as two decimals, or null with none. */
export function openingOf(personId: number, periodId: number): string | null {
  return openings.list.find((o) => o.personId === personId && o.periodId === periodId)?.amount ?? null;
}

/** Pastes lines of name,period,amount; all are checked first, any error refusing the whole paste.
 *  Resolves to how many lines went through, with the sheet's openings re-read. */
export async function importOpenings(sheet: string, text: string): Promise<number> {
  const r = await postJson<{ added: number }>(`${base(sheet)}/import`, { text });
  if (openings.sheet === sheet) await loadOpenings(sheet).catch(() => {});
  return r.added;
}
