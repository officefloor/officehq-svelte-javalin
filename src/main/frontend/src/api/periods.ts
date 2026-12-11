import { getJson, postJson } from './http';

export interface Period {
  id: number;
  /** Unique on the sheet, without regard to case. */
  name: string;
  /** The first day of the period (YYYY-MM-DD), inclusive. */
  from: string;
  /** The last day of the period (YYYY-MM-DD), inclusive. */
  to: string;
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

/** The period whose dates contain `date` (YYYY-MM-DD), or undefined when none does. */
export function periodOn(periods: Period[], date: string): Period | undefined {
  return periods.find((p) => p.from <= date && date <= p.to);
}
