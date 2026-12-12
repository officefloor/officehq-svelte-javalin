// The signed-in user and the active sheet, shared by every component.
import { postJson } from '../api/http';
import { loadPeople } from './people.svelte';

export const session = $state({ user: '', sheet: '', today: '' });

export async function signIn(name: string): Promise<void> {
  const res = await postJson<{ name: string }>('/api/signin', { name });
  session.user = res.name;
}

export async function loadSheet(id: string): Promise<void> {
  const res = await postJson<{ id: string; today: string }>(`/api/sheets/${encodeURIComponent(id)}/load`, {});
  session.sheet = res.id;
  session.today = res.today;
  await loadPeople(res.id);
}

/** Change the active sheet's today: every date decision and default date in the sheet uses it. */
export async function setToday(date: string): Promise<void> {
  const res = await postJson<{ id: string; today: string }>(
    `/api/sheets/${encodeURIComponent(session.sheet)}/today`,
    { date },
  );
  if (res.id === session.sheet) session.today = res.today;
}
