import { getJson, postJson } from './http';

export interface Period {
  id: number;
  /** Unique on the sheet, without regard to case. */
  name: string;
  /** The first day of the period (YYYY-MM-DD), inclusive. */
  from: string;
  /** The last day of the period (YYYY-MM-DD), inclusive. */
  to: string;
  /** Whether the period is closed: no claim dated in it can be added, edited, opened, settled or voided. */
  closed: boolean;
  /** The due-total fixed when the period was closed (two decimals); null while it is open. */
  closedTotal: string | null;
  /** Each person's due-total for the period fixed when it was closed (two decimals), by person id;
   *  empty while it is open. A person added since has none: 0.00. */
  personTotals: Record<string, string>;
}

/** What the period form sends: a blank `from` takes the sheet's today. */
export interface PeriodInput {
  name: string;
  from: string;
  to: string;
}

function base(sheetId: string): string {
  return `/api/sheets/${encodeURIComponent(sheetId)}/periods`;
}

/** The sheet's periods, by from-date. */
export function listPeriods(sheetId: string): Promise<Period[]> {
  return getJson<Period[]>(base(sheetId));
}

/** Add a period; refused when its name is taken or it overlaps another period. */
export function addPeriod(sheetId: string, input: PeriodInput): Promise<Period> {
  return postJson<Period>(base(sheetId), input);
}

/** Generate one period per calendar month from `from`'s month to `to`'s month (blank dates take the
 *  sheet's today); months already named or overlapping a period are left out. Answers the periods
 *  made; refused (400) when `to` is before `from`. */
export function generatePeriods(sheetId: string, input: { from: string; to: string }): Promise<Period[]> {
  return postJson<Period[]>(`${base(sheetId)}/generate`, input);
}

/** Close a period, fixing its due-total; refused (409) when it is already closed. */
export function closePeriod(sheetId: string, id: number): Promise<Period> {
  return postJson<Period>(`${base(sheetId)}/${id}/close`, {});
}

/** Reopen a closed period, by the roles the permission matrix allows (steward unless set; 403 otherwise); refused (409) when it is open. */
export function reopenPeriod(sheetId: string, id: number): Promise<Period> {
  return postJson<Period>(`${base(sheetId)}/${id}/reopen`, {});
}

/** The period whose dates contain `date` (YYYY-MM-DD), or undefined when none does. */
export function periodOn(periods: Period[], date: string): Period | undefined {
  return periods.find((p) => p.from <= date && date <= p.to);
}
