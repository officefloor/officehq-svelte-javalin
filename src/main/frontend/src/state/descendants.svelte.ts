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
  /** Per grade: the due-totals of the people on it today, retired people left out (two decimals). */
  gradeDueTotals: Record<string, string>;
  /** Per claim status: how many claims are in it. */
  statusCounts: Record<string, number>;
  /** How many overdue claims count, over every descendant sheet. */
  overdueCount: number;
  /** Each descendant person's due-total (n/a left out), two decimals. */
  dueFigures: string[];
  /** Each descendant person's overdue-total, two decimals. */
  overdueFigures: string[];
  /** Each descendant person's name and aliases, as names are compared. */
  peopleKeys: string[][];
  /** Each descendant person's settled-total, two decimals. */
  settledFigures: string[];
  /** Each descendant person's open-total, two decimals. */
  openFigures: string[];
  /** Each descendant person's cut total, two decimals. */
  cutFigures: string[];
}

const NONE: DescendantTotals = { people: 0, dueTotal: '0.00', overdueTotal: '0.00', gradeDueTotals: {}, statusCounts: {}, overdueCount: 0,
  dueFigures: [], overdueFigures: [], peopleKeys: [], settledFigures: [], openFigures: [], cutFigures: [] };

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
