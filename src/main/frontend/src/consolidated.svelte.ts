// The active sheet's descendants (its children, the sheets naming it as their parent, their
// children, and so on): their figures added up, each sheet as it shows them. The screen's
// consolidated figures add the sheet's own to these. Re-read whenever a sheet is loaded.
import { getJson } from './api/http';
import { cents } from './claims.svelte';

type Figures = { people: number; dueTotal: string; overdueTotal: string };

export const descendants = $state<{ sheet: string | null; people: number; due: number; overdue: number }>({
  sheet: null,
  people: 0,
  due: 0,
  overdue: 0,
});

export async function loadDescendants(sheet: string): Promise<void> {
  descendants.sheet = sheet;
  descendants.people = 0;
  descendants.due = 0;
  descendants.overdue = 0;
  const f = await getJson<Figures>(`/api/sheets/${encodeURIComponent(sheet)}/descendants/figures`);
  if (descendants.sheet !== sheet) return;
  descendants.people = f.people;
  descendants.due = cents(f.dueTotal);
  descendants.overdue = cents(f.overdueTotal);
}
