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
  personDues: string[];
  personOverdues: string[];
  personNames: string[][];
  overdueCount: number;
  personSettleds: string[];
  personOpens: string[];
  personCuts: string[];
};

/** `own` is the sheet's own figures as the server works them out (as of the screen's date, when set). */
export const descendants = $state<{
  sheet: string | null; people: number; due: number; overdue: number;
  own: { people: number; due: number; overdue: number };
  /** Per grade: the due-totals (in cents) of the descendants' people on it, retired people left out. */
  gradeDue: Record<string, number>;
  /** Per status: how many of the descendants' claims have it. */
  statusCounts: Record<string, number>;
  /** Each descendant person's due-total in cents (n/a left out), for the trim over the whole tree. */
  personDues: number[];
  /** Each descendant person's overdue-total in cents, for the trim over the whole tree. */
  personOverdues: number[];
  /** Each descendant person's name and aliases, as names are compared (lower case). */
  personNames: string[][];
  /** How many of the descendants' claims that count are overdue. */
  overdueCount: number;
  /** Each descendant person's settled-total, open-total and cut total in cents, for the trim over the whole tree. */
  personSettleds: number[];
  personOpens: number[];
  personCuts: number[];
}>({
  sheet: null,
  people: 0,
  due: 0,
  overdue: 0,
  own: { people: 0, due: 0, overdue: 0 },
  gradeDue: {},
  statusCounts: {},
  personDues: [],
  personOverdues: [],
  personNames: [],
  overdueCount: 0,
  personSettleds: [],
  personOpens: [],
  personCuts: [],
});

export async function loadDescendants(sheet: string): Promise<void> {
  descendants.sheet = sheet;
  descendants.people = 0;
  descendants.due = 0;
  descendants.overdue = 0;
  descendants.own = { people: 0, due: 0, overdue: 0 };
  descendants.gradeDue = {};
  descendants.statusCounts = {};
  descendants.personDues = [];
  descendants.personOverdues = [];
  descendants.personNames = [];
  descendants.overdueCount = 0;
  descendants.personSettleds = [];
  descendants.personOpens = [];
  descendants.personCuts = [];
  const f = await getJson<Consolidated>(`/api/sheets/${encodeURIComponent(sheet)}/descendants/figures`);
  if (descendants.sheet !== sheet) return;
  descendants.people = f.people;
  descendants.due = cents(f.dueTotal);
  descendants.overdue = cents(f.overdueTotal);
  descendants.own = { people: f.own.people, due: cents(f.own.dueTotal), overdue: cents(f.own.overdueTotal) };
  descendants.gradeDue = Object.fromEntries(Object.entries(f.gradeDueTotals).map(([g, d]) => [g, cents(d)]));
  descendants.statusCounts = f.statusCounts;
  descendants.personDues = f.personDues.map(cents);
  descendants.personOverdues = f.personOverdues.map(cents);
  descendants.personNames = f.personNames;
  descendants.overdueCount = f.overdueCount;
  descendants.personSettleds = f.personSettleds.map(cents);
  descendants.personOpens = f.personOpens.map(cents);
  descendants.personCuts = f.personCuts.map(cents);
}

/** How many people there are among these, each counted once: people whose names or aliases match
 *  (as names are compared, without regard to case) are one person, transitively. */
export function distinctPeople(names: string[][]): number {
  const parent = names.map((_, i) => i);
  const find = (i: number): number => (parent[i] === i ? i : (parent[i] = find(parent[i])));
  const owner = new Map<string, number>();
  names.forEach((keys, i) => {
    for (const k of keys) {
      const key = k.trim().toLowerCase();
      const j = owner.get(key);
      if (j === undefined) owner.set(key, i);
      else parent[find(i)] = find(j);
    }
  });
  return names.filter((_, i) => find(i) === i).length;
}
