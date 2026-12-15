// The active sheet's periods, by from-date. Re-read from the store whenever a sheet is loaded. Each
// has a name unique on the sheet and a from and to date, inclusive; no two overlap. A claim belongs
// to the period whose dates contain its due-by (as fixed at its creation), or to none. A closed
// period's due-total was fixed when it was closed; no claim due by a date inside it can be added, edited, opened, settled or voided. A steward
// can reopen a closed period, making its due-total live again. A soft-closed period's figures are
// fixed as for a close (its due-total, and every pool member's cut), but its claims can still be changed; it can be closed (fixed afresh) or reopened.
// A steward can lock a period, and unlock it; a locked period cannot be reopened.
// A period may cap how many OPEN or PENDING claims each person has in it: opening one more is refused.
import { getJson, postJson } from './api/http';
import { loadOpenings } from './openings.svelte';

/** `from` and `to` are yyyy-mm-dd, both inclusive; `closedTotal` is the due-total fixed on closing (null while open);
 *  `closedTotals` each person's due-total for it fixed then, by person id (empty while open; a person
 *  added since has none, and shows 0.00); `closedCarried` each person's carried figure for it fixed then,
 *  by person id, the same way; `closedCuts` every pool member's cut for it fixed then, by pool name and
 *  member key (empty while open; a pool that showed no cuts has none). */
export type Period = { id: number; name: string; from: string; to: string; closed: boolean; closedTotal: string | null;
  closedTotals: Record<string, string>; softClosed: boolean; cap: number | null; closedCarried: Record<string, string>;
  locked: boolean; closedCuts: Record<string, Record<string, string>> };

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

/** `cap` is a whole number (as typed) capping each person's OPEN or PENDING claims in the period, or '' for none. */
export async function addPeriod(sheet: string, name: string, from: string, to: string, cap = ''): Promise<void> {
  const p = await postJson<Period>(base(sheet), { name, from, to, cap });
  if (periods.sheet !== sheet || periods.list.some((x) => x.id === p.id)) return;
  periods.list = [...periods.list, p].sort((a, b) => a.from.localeCompare(b.from));
}

/** Generates one period per month from `from`'s month to `to`'s; resolves to how many were made. */
export async function generatePeriods(sheet: string, from: string, to: string): Promise<number> {
  const r = await postJson<{ made: number; periods: Period[] }>(`${base(sheet)}/generate`, { from, to });
  if (periods.sheet === sheet) {
    const fresh = r.periods.filter((p) => !periods.list.some((x) => x.id === p.id));
    periods.list = [...periods.list, ...fresh].sort((a, b) => a.from.localeCompare(b.from));
  }
  return r.made;
}

/** Generates fiscal year FY<year>'s twelve monthly periods as generatePeriods does; resolves to how many were made. */
export async function generateFiscalYear(sheet: string, year: string): Promise<number> {
  const r = await postJson<{ made: number; periods: Period[] }>(`${base(sheet)}/generate-fy`, { year });
  if (periods.sheet === sheet) {
    const fresh = r.periods.filter((p) => !periods.list.some((x) => x.id === p.id));
    periods.list = [...periods.list, ...fresh].sort((a, b) => a.from.localeCompare(b.from));
  }
  return r.made;
}

/** Rolls fiscal year FY<year> over (a steward only): generates the next fiscal year's periods as
 *  generateFiscalYear does and carries each person's open figure at the old year's end into the new
 *  year's first period as an opening balance; resolves to how many periods were made. */
export async function rollover(sheet: string, year: string): Promise<number> {
  const r = await postJson<{ made: number; periods: Period[] }>(`${base(sheet)}/rollover`, { year });
  if (periods.sheet === sheet) {
    const fresh = r.periods.filter((p) => !periods.list.some((x) => x.id === p.id));
    periods.list = [...periods.list, ...fresh].sort((a, b) => a.from.localeCompare(b.from));
    await loadOpenings(sheet).catch(() => {});
  }
  return r.made;
}

/** Undoes the sheet's last rollover (only the steward who made it, on the same sheet-today, and
 *  while no claim belongs to a period it generated): the periods it generated are removed and the
 *  opening balances it set taken back; the sheet's periods and openings are re-read. */
export async function undoRollover(sheet: string): Promise<void> {
  const list = await postJson<Period[]>(`${base(sheet)}/rollover/undo`, {});
  if (periods.sheet === sheet) {
    periods.list = list;
    await loadOpenings(sheet).catch(() => {});
  }
}

/** Generates the four calendar quarters of `year`, named <yyyy>-Q1 to <yyyy>-Q4, as the period form
 *  adds them (one whose name is taken or whose days overlap a period is left out); resolves to how many were made. */
export async function generateQuarters(sheet: string, year: string): Promise<number> {
  const r = await postJson<{ made: number; periods: Period[] }>(`${base(sheet)}/generate-quarters`, { year });
  if (periods.sheet === sheet) {
    const fresh = r.periods.filter((p) => !periods.list.some((x) => x.id === p.id));
    periods.list = [...periods.list, ...fresh].sort((a, b) => a.from.localeCompare(b.from));
  }
  return r.made;
}

/** Closes a period, fixing its due-total as it stands now. */
export async function closePeriod(sheet: string, id: number): Promise<void> {
  const p = await postJson<Period>(`${base(sheet)}/${id}/close`, {});
  if (periods.sheet !== sheet) return;
  const i = periods.list.findIndex((x) => x.id === p.id);
  if (i >= 0) periods.list[i] = p;
}

/** Soft-closes a period: its figures are fixed now, but its claims can still be changed. */
export async function softClosePeriod(sheet: string, id: number): Promise<void> {
  const p = await postJson<Period>(`${base(sheet)}/${id}/soft-close`, {});
  if (periods.sheet !== sheet) return;
  const i = periods.list.findIndex((x) => x.id === p.id);
  if (i >= 0) periods.list[i] = p;
}

/** Reopens a closed or soft-closed period (a steward only): its due-total is live again. */
export async function reopenPeriod(sheet: string, id: number): Promise<void> {
  const p = await postJson<Period>(`${base(sheet)}/${id}/reopen`, {});
  if (periods.sheet !== sheet) return;
  const i = periods.list.findIndex((x) => x.id === p.id);
  if (i >= 0) periods.list[i] = p;
}

/** Locks (or, with `lock` false, unlocks) a period (a steward only); a locked period cannot be reopened. */
export async function setPeriodLocked(sheet: string, id: number, lock: boolean): Promise<void> {
  const p = await postJson<Period>(`${base(sheet)}/${id}/${lock ? 'lock' : 'unlock'}`, {});
  if (periods.sheet !== sheet) return;
  const i = periods.list.findIndex((x) => x.id === p.id);
  if (i >= 0) periods.list[i] = p;
}
