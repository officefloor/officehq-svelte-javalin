// The signed-in user and the active sheet, shared by every part of the screen.
import { postJson } from './api/http';

// `today` is the active sheet's own date (YYYY-MM-DD): every date default and date-dependent
// decision on the screen uses it, never the real clock.
// `archived`: an archived sheet stays visible and refuses every change.
export const session = $state<{ user: string | null; sheet: string | null; today: string | null; archived: boolean }>({
  user: null,
  sheet: null,
  today: null,
  archived: false,
});

export async function signIn(name: string): Promise<void> {
  const res = await postJson<{ name: string }>('/api/signin', { name });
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
