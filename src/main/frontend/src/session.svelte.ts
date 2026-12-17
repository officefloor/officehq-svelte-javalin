// Who is signed in and which sheet is active, shared by every component.
import { postJson, setActingUser, setAsOfDate, setPreviewDate } from './api/http';
import { people, loadPeople, releaseClaimLocks } from './people.svelte';
import { rates, loadRates } from './rates.svelte';
import { periods, loadPeriods } from './periods.svelte';
import { loadSettings, clearSettings } from './settings.svelte';
import { loadDelegations, clearDelegations } from './delegations.svelte';
import { loadHolidays, clearHolidays } from './holidays.svelte';
import { loadGrades, clearGrades } from './grades.svelte';
import { loadNotes, clearNotes } from './notes.svelte';
import { loadVoidReasons, clearVoidReasons } from './voidReasons.svelte';
import { loadTemplates, clearTemplates } from './templates.svelte';
import { loadPools, clearPools } from './pools.svelte';
import { loadCrews, clearCrews } from './crews.svelte';
import { loadPlans, clearPlans } from './plans.svelte';
import { loadTags, clearTags } from './tags.svelte';
import { locale, loadLocale } from './locale.svelte';

// `today` is the date every figure is worked out at: the sheet's today, or the as-of date while one
// is set (`asOf`, this screen's own: the sheet is shown as it stood at the end of that date).
// `sheetToday` is the sheet's today as the sheet shows it (the as-of date under one), the date every
// change uses; `preview` is this screen's own preview date: while it is set (and no as-of date is),
// `today` is it, and every figure is worked out as if the sheet's today were that date.
// `parent` is the sheet's parent sheet id ('' when none).
export const session = $state<{ user: string | null; sheet: string | null; today: string | null; sheetToday: string | null; preview: string | null; archived: boolean; asOf: string | null; parent: string; descendants: Descendants }>({
  user: null,
  sheet: null,
  today: null,
  sheetToday: null,
  preview: null,
  archived: false,
  asOf: null,
  parent: '',
  descendants: noDescendants(),
});

type SheetResponse = { id: string; today: string; archived: boolean; parent: string; descendants?: Descendants };

/** One person of a descendant sheet: their due-total ('n/a' when none), overdue-total and their
 *  name and aliases as names are compared, the count of their counted overdue claims, and their
 *  settled-total, open-total and cut total. */
export type Member = {
  due: string;
  overdue: string;
  keys: string[];
  overdueCount: number;
  settled: string;
  open: string;
  cut: string;
};

/** The figures of the sheet's descendants (the sheet itself left out). */
export type Descendants = {
  /** Every person of the descendant sheets. */
  members: Member[];
  /** Per grade: the due-totals of the people on it (retired people left out), added up. */
  gradeDue: Record<string, string>;
  /** Per status: the count of claims in it. */
  statuses: Record<string, number>;
};

function noDescendants(): Descendants {
  return { members: [], gradeDue: {}, statuses: {} };
}

/** Sign in by name; there is no password. */
export function signIn(name: string): void {
  const user = name.trim();
  if (!user) throw new Error('Enter a name to sign in.');
  session.user = user;
  setActingUser(user);
  session.sheet = null;
  session.today = null;
  session.sheetToday = null;
  session.preview = null;
  session.archived = false;
  session.asOf = null;
  session.parent = '';
  session.descendants = noDescendants();
  setAsOfDate(null);
  setPreviewDate(null);
  people.list = [];
  rates.list = [];
  rates.inherited = [];
  periods.list = [];
  clearSettings();
  clearDelegations();
  clearHolidays();
  clearGrades();
  clearNotes();
  clearVoidReasons();
  clearTemplates();
  clearPools();
  clearCrews();
  clearPlans();
  clearTags();
  locale.current = 'en';
  void loadLocale().catch(() => { /* shown as en until the next load */ });
}

/** Load a sheet by id; an id never used before starts an empty sheet. */
export async function loadSheet(id: string): Promise<void> {
  const sheet = id.trim();
  if (!sheet) throw new Error('Enter a sheet id.');
  const res = await postJson<SheetResponse>(`/api/sheets/${encodeURIComponent(sheet)}/load`, {});
  await Promise.all([loadPeople(res.id), loadRates(res.id), loadPeriods(res.id), loadSettings(res.id), loadDelegations(res.id), loadHolidays(res.id), loadGrades(res.id), loadNotes(res.id), loadVoidReasons(res.id), loadTemplates(res.id), loadPools(res.id), loadCrews(res.id), loadPlans(res.id), loadTags(res.id), loadLocale()]);
  session.sheet = res.id;
  session.sheetToday = res.today;
  session.today = figuresDay();
  session.archived = res.archived;
  session.parent = res.parent ?? '';
  session.descendants = res.descendants ?? noDescendants();
}

/** Change the active sheet's today: the date every date decision and default date uses. */
export async function setToday(date: string): Promise<void> {
  if (session.sheet === null) throw new Error('Load a sheet first.');
  const value = date.trim();
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value)) throw new Error('Enter today as a date (YYYY-MM-DD).');
  const res = await postJson<SheetResponse>(`/api/sheets/${encodeURIComponent(session.sheet)}/today`, { date: value });
  // A new today may have auto closed periods past their grace days, and moves the plans' next dates.
  await Promise.all([loadPeriods(session.sheet), loadPlans(session.sheet)]);
  if (res.today !== session.sheetToday) releaseClaimLocks();
  session.sheetToday = res.today;
  session.today = figuresDay();
}

/** The date the screen's figures are worked out at: the preview date, else the sheet's today. */
function figuresDay(): string | null {
  return session.preview !== null && session.asOf === null ? session.preview : session.sheetToday;
}

/** Archive the active sheet (a steward only): everything stays visible and every change is refused. */
export async function archiveSheet(): Promise<void> {
  if (session.sheet === null) throw new Error('Load a sheet first.');
  const res = await postJson<SheetResponse>(`/api/sheets/${encodeURIComponent(session.sheet)}/archive`, {});
  session.archived = res.archived;
}

/** Clone the active sheet to another id (a steward only; the other sheet must never have been used): answers the id cloned to. */
export async function cloneSheet(to: string): Promise<string> {
  if (session.sheet === null) throw new Error('Load a sheet first.');
  const target = to.trim();
  if (target === '') throw new Error('Enter the id of the sheet to clone to.');
  const res = await postJson<{ clonedTo: string }>(`/api/sheets/${encodeURIComponent(session.sheet)}/clone`, { to: target });
  return res.clonedTo;
}

/** Show the active sheet as it stood at the end of a date (this screen only); every change is refused. */
export async function setAsOf(date: string): Promise<void> {
  if (session.sheet === null) throw new Error('Load a sheet first.');
  const value = date.trim();
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value) || Number.isNaN(Date.parse(value))) {
    throw new Error('Enter the as-of date as a date (YYYY-MM-DD).');
  }
  await showAsOf(value);
}

/** Show the active sheet as it is now again. */
export async function clearAsOf(): Promise<void> {
  if (session.sheet === null) throw new Error('Load a sheet first.');
  await showAsOf(null);
}

async function showAsOf(date: string | null): Promise<void> {
  const was = session.asOf;
  setAsOfDate(date);
  try {
    await loadSheet(session.sheet!);
  } catch (e) {
    setAsOfDate(was);
    throw e;
  }
  session.asOf = date;
}

/** Show every figure on this screen as if the sheet's today were a date, over the sheet's current
 *  records (this screen only); every change still uses the sheet's real today. */
export async function setPreview(date: string): Promise<void> {
  if (session.sheet === null) throw new Error('Load a sheet first.');
  const value = date.trim();
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value) || Number.isNaN(Date.parse(value))) {
    throw new Error('Enter the preview date as a date (YYYY-MM-DD).');
  }
  await showPreview(value);
}

/** Show the figures at the sheet's real today again. */
export async function clearPreview(): Promise<void> {
  if (session.sheet === null) throw new Error('Load a sheet first.');
  await showPreview(null);
}

async function showPreview(date: string | null): Promise<void> {
  const was = session.preview;
  setPreviewDate(date);
  session.preview = date;
  try {
    await loadSheet(session.sheet!);
  } catch (e) {
    setPreviewDate(was);
    session.preview = was;
    session.today = figuresDay();
    throw e;
  }
}
