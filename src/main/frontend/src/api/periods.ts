import { getJson, postJson } from './http';

export interface Period {
  id: number;
  /** Unique on the sheet, without regard to case. */
  name: string;
  /** The first day of the period (YYYY-MM-DD), inclusive. */
  from: string;
  /** The last day of the period (YYYY-MM-DD), inclusive. */
  to: string;
  /** Whether the period is closed: no claim due by a day in it can be added, edited, opened, settled or voided. */
  closed: boolean;
  /** Whether the period is soft-closed: its figures are fixed as for a close, but claims due by a day in it
   *  may still be added and changed (an added one is a late entry). A soft-closed period is not closed. */
  soft: boolean;
  /** The due-total fixed when the period was closed or soft-closed (two decimals); null while it is open. */
  closedTotal: string | null;
  /** Each person's due-total for the period fixed when it was closed (two decimals), by person id;
   *  empty while it is open. A person added since has none: 0.00. */
  personTotals: Record<string, string>;
  /** Each person's carried figure for the period fixed when it was closed or soft-closed (two decimals),
   *  by person id; empty while it is open. A person added since has none: 0.00. */
  personCarried?: Record<string, string>;
  /** Each person's opening balance pasted for the period (two decimals), by person id; none: 0.00.
   *  An open period's carried figure includes it. */
  personOpenings?: Record<string, string>;
  /** The most OPEN or PENDING claims a person may have in the period (a whole number of at least 1);
   *  null for none. */
  cap: number | null;
  /** Whether a steward has locked the period: a locked period cannot be reopened. */
  locked: boolean;
}

/** What the period form sends: a blank `from` takes the sheet's today. */
export interface PeriodInput {
  name: string;
  from: string;
  to: string;
  /** A whole number of at least 1; blank for no cap. */
  cap: string;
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

/** Generate the fiscal year FY`year`'s twelve monthly periods, from the sheet's fiscal year start month
 *  of `year`, as generatePeriods makes them. Answers the periods made; refused (400) when the year is
 *  not YYYY. */
export function generateFiscalYear(sheetId: string, year: string): Promise<Period[]> {
  return postJson<Period[]>(`${base(sheetId)}/generate-fy`, { year });
}

/** Roll the fiscal year FY`year` over, by a steward only (403 otherwise): makes the next fiscal year's
 *  periods as generateFiscalYear does and adds each person's open figure at the old year's end to their
 *  opening balance for the new year's first period. Refused (400) when the year is not YYYY, (409) when
 *  the year has no periods. Answers how many periods were made. */
export function rolloverYear(sheetId: string, year: string): Promise<{ made: number; periods: Period[] }> {
  return postJson<{ made: number; periods: Period[] }>(`${base(sheetId)}/rollover`, { year });
}

/** Undo the sheet's last rollover, by the steward who made it (403 otherwise) on the sheet-today it was
 *  made: removes the periods it made and takes back the opening balances it set. Refused (409) when there
 *  is none to undo, the day has moved on, or a claim is dated in a period it made. */
export function undoRollover(sheetId: string): Promise<void> {
  return postJson<void>(`${base(sheetId)}/rollover/undo`, {});
}

/** Close a period (open or soft-closed), fixing its due-total afresh; refused (409) when it is already closed. */
export function closePeriod(sheetId: string, id: number): Promise<Period> {
  return postJson<Period>(`${base(sheetId)}/${id}/close`, {});
}

/** Soft-close a period, fixing its figures but leaving its claims open to change, by the roles that may
 *  close a period (403 otherwise); refused (409) when it is closed or soft-closed. */
export function softClosePeriod(sheetId: string, id: number): Promise<Period> {
  return postJson<Period>(`${base(sheetId)}/${id}/soft-close`, {});
}

/** Reopen a closed or soft-closed period, by the roles the permission matrix allows (steward unless set; 403 otherwise); refused (409) when it is open or locked. */
export function reopenPeriod(sheetId: string, id: number): Promise<Period> {
  return postJson<Period>(`${base(sheetId)}/${id}/reopen`, {});
}

/** Lock a period, by a steward only (403 otherwise); refused (409) when it is already locked. */
export function lockPeriod(sheetId: string, id: number): Promise<Period> {
  return postJson<Period>(`${base(sheetId)}/${id}/lock`, {});
}

/** Unlock a locked period, by a steward only (403 otherwise); refused (409) when it is not locked. */
export function unlockPeriod(sheetId: string, id: number): Promise<Period> {
  return postJson<Period>(`${base(sheetId)}/${id}/unlock`, {});
}

/** The period whose dates contain `date` (YYYY-MM-DD), or undefined when none does. */
export function periodOn(periods: Period[], date: string): Period | undefined {
  return periods.find((p) => p.from <= date && date <= p.to);
}

/** Paste opening balances, lines of name,period,amount: each adds its amount to the person's carried
 *  figure for the period. All lines are checked first; any error refuses the whole paste. Answers how
 *  many lines went through. */
export function pasteOpenings(sheetId: string, text: string): Promise<{ added: number }> {
  return postJson<{ added: number }>(`/api/sheets/${encodeURIComponent(sheetId)}/openings`, { text });
}

/** Generate the four calendar quarters of `year`, named yyyy-Q1 to yyyy-Q4; quarters already named or
 *  overlapping a period are left out. Answers the periods made; refused (400) when the year is not YYYY. */
export function generateQuarters(sheetId: string, year: string): Promise<Period[]> {
  return postJson<Period[]>(`${base(sheetId)}/generate-quarters`, { year });
}
