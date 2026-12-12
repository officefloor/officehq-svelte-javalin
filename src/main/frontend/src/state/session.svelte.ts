// The signed-in user and the active sheet, shared by every component.
import { postJson } from '../api/http';
import { loadPeople, loadWatches } from './people.svelte';
import { periods, fetchPeriods } from './periods.svelte';
import { claims } from './claims.svelte';
import { view } from './view.svelte';
import { useLocale } from './locale.svelte';
import { useColumns } from './columns.svelte';

// `loaded` is the active sheet once its people and claims are on screen (blank while loading).
export const session = $state({ user: '', sheet: '', loaded: '', today: '', archived: false });

/** The date every figure on screen is worked out for: the preview date while one is set, else the
 *  as-of date while one is set, else the sheet's today. Changes use the sheet's real today
 *  (`session.today`) and the server's, never this. */
export function sheetToday(): string {
  return view.preview || view.asOf || session.today;
}

/** Show the sheet's figures as if its today were `date` (blank: the sheet's real today), over its
 *  current records, re-read from the store. This screen's only. */
export async function setPreview(date: string): Promise<void> {
  view.preview = date;
  if (session.sheet) await loadPeople(session.sheet);
  // Only the latest preview date asked for is shown, once its figures are on screen.
  if (view.preview === date) view.previewShown = date;
}

/** Show the sheet as of the end of `date` (blank: as it stands), re-read from the store. */
export async function setAsOf(date: string): Promise<void> {
  view.asOf = date;
  if (session.sheet) await loadPeople(session.sheet);
  // Only the latest as-of date asked for is shown, once its figures are on screen.
  if (view.asOf === date) view.shown = date;
}

export async function signIn(name: string): Promise<void> {
  const res = await postJson<{ name: string; locale: string; hidden: string[] }>('/api/signin', { name });
  useLocale(res.locale);
  useColumns(res.hidden);
  session.user = res.name;
  // What the signed-in user watches is theirs: re-read it for the sheet already shown.
  if (session.sheet) await loadWatches(session.sheet);
}

export async function loadSheet(id: string): Promise<void> {
  const res = await postJson<{ id: string; today: string; archived: boolean; lastBatch: number }>(
    `/api/sheets/${encodeURIComponent(id)}/load`,
    {},
  );
  session.sheet = res.id;
  session.loaded = '';
  session.today = res.today;
  session.archived = res.archived;
  claims.lastBatch = res.lastBatch;
  try {
    await loadPeople(res.id);
  } finally {
    if (session.sheet === res.id) session.loaded = res.id;
  }
}

/** Change the active sheet's today: every date decision and default date in the sheet uses it. */
export async function setToday(date: string): Promise<void> {
  const res = await postJson<{ id: string; today: string }>(
    `/api/sheets/${encodeURIComponent(session.sheet)}/today`,
    { date },
  );
  if (res.id !== session.sheet) return;
  // A new today releases every claim lock, closing any open claim editor.
  if (res.today !== session.today) claims.locks = {};
  session.today = res.today;
  // A new today may have closed periods past their grace days.
  const list = await fetchPeriods(res.id);
  if (periods.sheet === res.id) periods.list = list;
}

/** Archive the active sheet (a steward only): everything stays visible, every change is refused. */
export async function archiveSheet(): Promise<void> {
  const res = await postJson<{ id: string; archived: boolean }>(
    `/api/sheets/${encodeURIComponent(session.sheet)}/archive`,
    {},
  );
  if (res.id !== session.sheet) return;
  session.archived = res.archived;
}

/** Clone the active sheet (a steward only) to `to`, an id never used: the id of the sheet made. */
export async function cloneSheet(to: string): Promise<string> {
  const res = await postJson<{ sheet: string; to: string }>(
    `/api/sheets/${encodeURIComponent(session.sheet)}/clone`,
    { to },
  );
  return res.to;
}
