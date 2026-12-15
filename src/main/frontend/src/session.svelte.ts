// The signed-in user and the active sheet, shared by every part of the screen.
import { postJson } from './api/http';
import { locale, type Locale } from './locale.svelte';
import { columns, type Column } from './columns.svelte';
import { asOf } from './asof.svelte';
import { preview } from './preview.svelte';

// `today` is the active sheet's own date (YYYY-MM-DD): every date default and date-dependent
// decision on the screen uses it, never the real clock.
// `archived`: an archived sheet stays visible and refuses every change.
export const session = $state<{ user: string | null; sheet: string | null; today: string | null; archived: boolean }>({
  user: null,
  sheet: null,
  today: null,
  archived: false,
});

/** The date every figure on the screen is worked out on: the screen's preview date while one is set (and the
 *  sheet is not shown as of a date), else the sheet's today. Changes and their checks use `session.today`. */
export function shownToday(): string | null {
  return asOf.date === null && preview.date !== null ? preview.date : session.today;
}

export async function signIn(name: string): Promise<void> {
  const res = await postJson<{ name: string; locale: Locale; hiddenColumns: Column[] }>('/api/signin', { name });
  locale.current = res.locale;
  columns.hidden = res.hiddenColumns ?? [];
  session.user = res.name;
}

export async function loadSheet(id: string): Promise<void> {
  const res = await postJson<{ id: string; today: string; archived: boolean }>('/api/sheets/load', { id, user: session.user });
  session.sheet = res.id;
  session.today = res.today;
  session.archived = res.archived;
}

export async function setToday(today: string): Promise<void> {
  const res = await postJson<{ id: string; today: string }>('/api/sheets/today', {
    id: session.sheet,
    user: session.user,
    today,
  });
  if (res.id === session.sheet) session.today = res.today;
}

export async function archiveSheet(): Promise<void> {
  const res = await postJson<{ id: string; archived: boolean }>('/api/sheets/archive', { id: session.sheet, user: session.user });
  if (res.id === session.sheet) session.archived = res.archived;
}

/** Clone the active sheet to another sheet id (one never used); gives the id cloned to. */
export async function cloneSheet(to: string): Promise<string> {
  const res = await postJson<{ id: string; to: string }>('/api/sheets/clone', { id: session.sheet, user: session.user, to });
  return res.to;
}
