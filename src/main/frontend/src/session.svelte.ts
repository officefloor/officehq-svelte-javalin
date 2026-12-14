// Who is signed in and which sheet is active. Shared reactive state for the whole screen.
import { getJson, postJson, setUser } from './api/http';

export const session = $state<{ user: string | null; sheet: string | null }>({
  user: null,
  sheet: null,
});

export async function signIn(name: string): Promise<void> {
  const res = await postJson<{ name: string }>('/api/signin', { name });
  setUser(res.name);
  session.user = res.name;
  session.sheet = null;
}

export async function loadSheet(id: string): Promise<void> {
  const res = await getJson<{ id: string }>(`/api/sheets/${encodeURIComponent(id)}`);
  session.sheet = res.id;
}
