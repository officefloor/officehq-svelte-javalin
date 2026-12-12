// The figures of the active sheet's descendants (the sheets naming it as their parent, then theirs,
// and so on) added up, each sheet's as that sheet shows it (while the screen shows the sheet as of a
// date, each as it stood at the end of that day, with that date as its today). Loaded with the sheet's people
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

export const descendants = $state<{ sheet: string; totals: DescendantTotals }>({
  sheet: '',
  totals: NONE,
});

export function clearDescendants(sheet: string): void {
  descendants.sheet = sheet;
  descendants.totals = NONE;
}

export function fetchDescendants(sheet: string): Promise<DescendantTotals> {
  return getJson<DescendantTotals>(`/api/sheets/${encodeURIComponent(sheet)}/descendants/totals`);
}
