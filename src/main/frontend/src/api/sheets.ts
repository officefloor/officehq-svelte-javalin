import { getJson, postJson } from './http';

export interface Sheet {
  id: string;
  /** The sheet's today (YYYY-MM-DD): the date every date-dependent decision on the sheet uses. */
  today: string;
  /** Whether the sheet is archived: it stays visible and refuses every change. */
  archived: boolean;
  /** The number of the sheet's last settle batch (a bulk settle that settled at least one claim); 0 when none. */
  lastSettleBatch: number;
}

/** Load a sheet by id; an id never used before starts an empty sheet. */
export function loadSheet(id: string): Promise<Sheet> {
  return postJson<Sheet>(`/api/sheets/${encodeURIComponent(id)}/load`, {});
}

/** Load a sheet as it stood at the end of a date ('' for as it stands now). */
export function loadSheetAsOf(id: string, asOf: string): Promise<Sheet> {
  return postJson<Sheet>(`/api/sheets/${encodeURIComponent(id)}/load`, {}, { 'X-As-Of': asOf });
}

/** Archive a sheet (a steward only). */
export function archiveSheet(id: string): Promise<Sheet> {
  return postJson<Sheet>(`/api/sheets/${encodeURIComponent(id)}/archive`, {});
}

/** Clone a sheet to another, never used, id (a steward only). */
export function cloneSheet(id: string, to: string): Promise<{ from: string; to: string }> {
  return postJson<{ from: string; to: string }>(`/api/sheets/${encodeURIComponent(id)}/clone`, { to });
}

/** Change a sheet's today. */
export function setSheetToday(id: string, today: string): Promise<Sheet> {
  return postJson<Sheet>(`/api/sheets/${encodeURIComponent(id)}/today`, { today });
}

/** The figures of every sheet below a sheet (its children, theirs and so on), each as it shows them, added up. */
export interface DescendantFigures {
  /** How many descendant sheets there are. */
  sheets: number;
  peopleCount: number;
  /** In cents. */
  dueTotal: number;
  /** In cents. */
  overdueTotal: number;
  /** Per grade, the due-totals of the people on it (retired left out) over the whole tree — the
   *  sheet itself included — in cents. */
  treeGradeDue: Record<string, number>;
  /** Per status, the count of claims in it over the whole tree, the sheet itself included. */
  treeStatusCounts: Record<string, number>;
  /** Each included person's due figure in cents (n/a left out). */
  dueFigures: number[];
  /** Each included person's overdue figure in cents. */
  overdueFigures: number[];
  /** Each included person's name and aliases, as names are compared (trimmed, lower case). */
  personKeys: string[][];
  /** Per status, the count of claims in it over the descendants only, the sheet itself left out. */
  descendantStatusCounts?: Record<string, number>;
  /** The count of overdue claims (among those that count) over the descendants only. */
  descendantOverdueCount?: number;
  /** The settled-, open- and cut figures over the tree, each trimmed once, in cents. */
  settledTotal?: number;
  openTotal?: number;
  cutTotal?: number;
  /** Each included person's settled, open and cut figure in cents. */
  settledFigures?: number[];
  openFigures?: number[];
  cutFigures?: number[];
}

/** Read the added-up figures of a sheet's descendants, as they stand now (while the screen shows an
 *  as-of date, each as it stood at the end of that date); with `self`, the sheet's own figures are
 *  added in too (sheets does not count it). */
/** How many distinct people there are among those named by `keys` (each person's name and aliases,
 *  as compared): people sharing a name or alias, directly or through others, are one. */
export function distinctPeople(keys: string[][]): number {
  const parent = keys.map((_, i) => i);
  const root = (i: number): number => {
    while (parent[i] !== i) i = parent[i] = parent[parent[i]];
    return i;
  };
  const firstWith = new Map<string, number>();
  keys.forEach((ks, i) => {
    for (const k of ks) {
      if (k === '') continue;
      const j = firstWith.get(k);
      if (j === undefined) firstWith.set(k, i);
      else {
        const a = root(i), b = root(j);
        if (a !== b) parent[a] = b;
      }
    }
  });
  return keys.filter((_, i) => root(i) === i).length;
}

export function getDescendants(id: string, self = false): Promise<DescendantFigures> {
  return getJson<DescendantFigures>(`/api/sheets/${encodeURIComponent(id)}/descendants${self ? '?self=true' : ''}`);
}

/** One person's line of a snapshot comparison; `then`/`now` are '' when there is no figure. */
export interface SnapshotLine {
  personId: number;
  name: string;
  then: string;
  now: string;
}

/** Compare two snapshot dates, per person in list order: the due-total snapshotted when the sheet's
 *  today was changed away from `from`, and likewise for `to` (the due-total now when `to` is ''). */
export function compareSnapshots(id: string, from: string, to: string): Promise<SnapshotLine[]> {
  const q = new URLSearchParams({ from, to });
  return getJson<SnapshotLine[]>(`/api/sheets/${encodeURIComponent(id)}/snapshots/compare?${q}`);
}

/** Another sheet's per-grade due-totals in cents, each as its own summary shows them; `exists` is
 *  false (no figures) for a sheet that was never started. */
export interface SheetComparison {
  exists: boolean;
  gradeDue: Record<string, number>;
}

export function compareSheet(id: string, other: string): Promise<SheetComparison> {
  return getJson<SheetComparison>(`/api/sheets/${encodeURIComponent(id)}/compare?${new URLSearchParams({ other })}`);
}
