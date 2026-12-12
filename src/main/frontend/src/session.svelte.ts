// The session: who is signed in and which sheet is active. Shared reactive state.
import { postJson } from './api/http';
import { loadPeriods } from './periods.svelte';

export const session = $state({ user: '', sheet: '', today: '', archived: false, loadCount: 0 });

export async function signIn(name: string): Promise<void> {
  const res = await postJson<{ user: string }>('/api/signin', { name });
  session.user = res.user;
  session.sheet = '';
  session.today = '';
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
    await loadPeriods(res.id).catch(() => {});
  }
}

/** Archive the active sheet (a steward only): everything stays visible, every change is refused. */
export async function archiveSheet(): Promise<void> {
  const res = await postJson<{ id: string; archived: boolean }>(
    `/api/sheets/${encodeURIComponent(session.sheet)}/archive`, {}, session.user);
  if (res.id === session.sheet) session.archived = res.archived;
}
