// The consolidated figures of the active sheet's descendants: its children (the sheets naming it as their
// parent), their children and so on, each sheet's figures as that sheet shows them, added up. The screen
// adds the active sheet's own figures to these; a sheet with no children shows its own. While an as-of date
// is set, every sheet of the tree is taken as it stood at the end of that day, with that date as its today.
import { getJson } from './api/http';
import { session } from './session.svelte';

/** The descendants' figures added up; while an as-of date is set, each descendant as it stood at the end of
 *  that day, with that date as its today (the tree is the one the sheets name now). */
export type Descendants = {
  sheets: number;
  people: number;
  dueTotal: string;
  overdueTotal: string;
  /** Per grade: the due-totals of the people on it (retired left out), added up over the descendants. */
  gradeDueTotals: Record<string, string>;
  /** Per status: how many of the descendants' claims are in it. */
  statusCounts: Record<string, number>;
};

const NONE: Descendants = { sheets: 0, people: 0, dueTotal: '0.00', overdueTotal: '0.00', gradeDueTotals: {}, statusCounts: {} };

export const descendants = $state<{ sheet: string | null; figures: Descendants }>({ sheet: null, figures: NONE });

/** Re-read the figures of `sheet`'s descendants from the store; a reply for a sheet no longer active is dropped. */
export async function loadDescendants(sheet: string): Promise<void> {
  if (descendants.sheet !== sheet) {
    descendants.sheet = sheet;
    descendants.figures = NONE;
  }
  const figures = await getJson<Descendants>(`/api/sheets/${encodeURIComponent(sheet)}/descendants`);
  if (session.sheet === sheet) {
    descendants.sheet = sheet;
    descendants.figures = figures;
  }
}
