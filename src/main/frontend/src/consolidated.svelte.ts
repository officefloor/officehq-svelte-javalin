// The active sheet's descendants (its children, the sheets naming it as their parent, their
// children, and so on): their figures added up, each sheet as it shows them (while the screen is
// shown as of a date, as it stood at the end of that date). The screen's consolidated figures add
// the sheet's own, as the screen shows them, to these. Re-read whenever a sheet is loaded.
import { getJson } from './api/http';
import { cents } from './claims.svelte';

type Figures = { people: number; dueTotal: string; overdueTotal: string };
type Consolidated = Figures & {
  own: Figures;
  gradeDueTotals: Record<string, string>;
  statusCounts: Record<string, number>;
};

/** `own` is the sheet's own figures as the server works them out (as of the screen's date, when set). */
export const descendants = $state<{
  sheet: string | null; people: number; due: number; overdue: number;
  own: { people: number; due: number; overdue: number };
  /** Per grade: the due-totals (in cents) of the descendants' people on it, retired people left out. */
  gradeDue: Record<string, number>;
  /** Per status: how many of the descendants' claims have it. */
  statusCounts: Record<string, number>;
}>({
  sheet: null,
  people: 0,
  due: 0,
  overdue: 0,
  own: { people: 0, due: 0, overdue: 0 },
  gradeDue: {},
  statusCounts: {},
});

export async function loadDescendants(sheet: string): Promise<void> {
  descendants.sheet = sheet;
  descendants.people = 0;
  descendants.due = 0;
  descendants.overdue = 0;
  descendants.own = { people: 0, due: 0, overdue: 0 };
  descendants.gradeDue = {};
  descendants.statusCounts = {};
  const f = await getJson<Consolidated>(`/api/sheets/${encodeURIComponent(sheet)}/descendants/figures`);
  if (descendants.sheet !== sheet) return;
  descendants.people = f.people;
  descendants.due = cents(f.dueTotal);
  descendants.overdue = cents(f.overdueTotal);
  descendants.own = { people: f.own.people, due: cents(f.own.dueTotal), overdue: cents(f.own.overdueTotal) };
  descendants.gradeDue = Object.fromEntries(Object.entries(f.gradeDueTotals).map(([g, d]) => [g, cents(d)]));
  descendants.statusCounts = f.statusCounts;
}
