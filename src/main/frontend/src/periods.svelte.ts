// The active sheet's periods, by from-date. Re-read from the store whenever a sheet is loaded. Each
// has a name unique on the sheet and a from and to date, inclusive; no two overlap. A claim belongs
// to the period whose dates contain its date, or to none.
import { getJson, postJson } from './api/http';

/** `from` and `to` are yyyy-mm-dd, both inclusive. */
export type Period = { id: number; name: string; from: string; to: string };

export const periods = $state<{ sheet: string | null; list: Period[] }>({ sheet: null, list: [] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/periods`;
}

/** The period whose dates contain a date (yyyy-mm-dd), or null with none. */
export function periodOf(date: string): Period | null {
  return periods.list.find((p) => p.from <= date && date <= p.to) ?? null;
}

export async function loadPeriods(sheet: string): Promise<void> {
  periods.sheet = sheet;
  periods.list = [];
  const list = await getJson<Period[]>(base(sheet));
  if (periods.sheet === sheet) periods.list = list;
}

export async function addPeriod(sheet: string, name: string, from: string, to: string): Promise<void> {
  const p = await postJson<Period>(base(sheet), { name, from, to });
  if (periods.sheet !== sheet || periods.list.some((x) => x.id === p.id)) return;
  periods.list = [...periods.list, p].sort((a, b) => a.from.localeCompare(b.from));
}
