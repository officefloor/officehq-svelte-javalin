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
}

/** Read the added-up figures of a sheet's descendants, as they stand now (while the screen shows an
 *  as-of date, each as it stood at the end of that date); with `self`, the sheet's own figures are
 *  added in too (sheets does not count it). */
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
