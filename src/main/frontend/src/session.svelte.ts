// The session: who is signed in and which sheet is active. Shared reactive state.
import { postJson, setAsOfHeader, setPreviewHeader } from './api/http';
import { loadPeriods } from './periods.svelte';
import { loadPlans } from './plans.svelte';
import { locale, DEFAULT_LOCALE, type Locale } from './locale.svelte';
import { columns } from './columns.svelte';

// asOf: the date this screen shows the sheet as of ('' for none); it belongs to this screen only.
// preview: the date this screen shows every figure as if it were the sheet's today ('' for none);
// it belongs to this screen only, and every change still uses the sheet's real today.
// shown: the sheet whose people and claims were last read in full for a load (the one before while a load is read).
export const session = $state({ user: '', sheet: '', today: '', archived: false, loadCount: 0, asOf: '', preview: '', shown: '' });

export async function signIn(name: string): Promise<void> {
  const res = await postJson<{ user: string; locale?: Locale; hiddenColumns?: string[] }>('/api/signin', { name });
  session.user = res.user;
  locale.current = res.locale ?? DEFAULT_LOCALE;
  columns.hidden = res.hiddenColumns ?? [];
  session.sheet = '';
  session.today = '';
  session.preview = '';
  setPreviewHeader('');
}

/** The day every figure on this screen is worked out on: the preview date while one is set,
 *  otherwise the sheet's today. A change, and every default it takes, uses the sheet's today. */
export function figureDay(): string {
  return session.preview || session.today;
}

export async function loadSheet(id: string): Promise<void> {
  const res = await postJson<{ id: string; today: string; archived: boolean }>(`/api/sheets/${encodeURIComponent(id)}/load`, {}, session.user);
  session.sheet = res.id;
  session.today = res.today;
  session.archived = res.archived;
  session.loadCount++;
}

/** Change the active sheet's today: the date every decision and default on the sheet uses. */
export async function setToday(date: string): Promise<void> {
  const res = await postJson<{ id: string; today: string }>(
    `/api/sheets/${encodeURIComponent(session.sheet)}/today`, { today: date }, session.user);
  if (res.id === session.sheet) {
    session.today = res.today;
    // A new today may close periods past their grace days: re-read them.
    // A plan's next dates follow the sheet's today: re-read the plans.
    await Promise.all([loadPeriods(res.id).catch(() => {}), loadPlans(res.id).catch(() => {})]);
  }
}

/** Archive the active sheet (a steward only): everything stays visible, every change is refused. */
export async function archiveSheet(): Promise<void> {
  const res = await postJson<{ id: string; archived: boolean }>(
    `/api/sheets/${encodeURIComponent(session.sheet)}/archive`, {}, session.user);
  if (res.id === session.sheet) session.archived = res.archived;
}

/** Clone the active sheet to another, never used, id (a steward only); answers that id. */
export async function cloneSheet(toSheet: string): Promise<string> {
  const res = await postJson<{ id: string; toSheet: string }>(
    `/api/sheets/${encodeURIComponent(session.sheet)}/clone`, { toSheet }, session.user);
  return res.toSheet;
}

/** Show the active sheet as it stood at the end of `date` (yyyy-mm-dd), or as it is now ('');
 *  the sheet is re-read, with the as-of date standing in for its today. */
export async function setAsOf(date: string): Promise<void> {
  const was = session.asOf;
  setAsOfHeader(date);
  try {
    if (session.sheet) await loadSheet(session.sheet);
  } catch (e) {
    setAsOfHeader(was);
    throw e;
  }
  session.asOf = date;
}

/** Show every figure of the active sheet as if its today were `date` (yyyy-mm-dd), or as it is (''):
 *  the sheet is re-read, over its current records, with the preview date standing in for its today. */
export async function setPreview(date: string): Promise<void> {
  const was = session.preview;
  setPreviewHeader(date);
  try {
    if (session.sheet) await loadSheet(session.sheet);
  } catch (e) {
    setPreviewHeader(was);
    throw e;
  }
  session.preview = date;
}
