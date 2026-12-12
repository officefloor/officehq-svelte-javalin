// The figures of the active sheet's descendants (the sheets naming it as their parent, then theirs,
// and so on) added up, each sheet's as that sheet shows it. Loaded with the sheet's people
// (people.svelte.ts); the screen adds the active sheet's own figures for the consolidated ones.
import { getJson } from '../api/http';

export interface DescendantTotals {
  people: number;
  /** Two decimals. */
  dueTotal: string;
  /** Two decimals. */
  overdueTotal: string;
}

const NONE: DescendantTotals = { people: 0, dueTotal: '0.00', overdueTotal: '0.00' };

/** `own`: the sheet's own figures as it stands now, loaded only while the screen shows it as of a
 *  date (the consolidated figures take the sheet's own part as it stands); null otherwise. */
export const descendants = $state<{ sheet: string; totals: DescendantTotals; own: DescendantTotals | null }>({
  sheet: '',
  totals: NONE,
  own: null,
});

export function clearDescendants(sheet: string): void {
  descendants.sheet = sheet;
  descendants.totals = NONE;
  descendants.own = null;
}

/** The sheet's own figures as it stands now, never as of a date. */
export function fetchOwnTotals(sheet: string): Promise<DescendantTotals> {
  return getJson<DescendantTotals>(`/api/sheet-totals/${encodeURIComponent(sheet)}`);
}

export function fetchDescendants(sheet: string): Promise<DescendantTotals> {
  return getJson<DescendantTotals>(`/api/sheets/${encodeURIComponent(sheet)}/descendants/totals`);
}
