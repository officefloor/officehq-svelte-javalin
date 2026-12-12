// The session: who is signed in and which sheet is active. Shared reactive state.
import { postJson } from './api/http';

export const session = $state({ user: '', sheet: '' });

export async function signIn(name: string): Promise<void> {
  const res = await postJson<{ user: string }>('/api/signin', { name });
  session.user = res.user;
  session.sheet = '';
}

export async function loadSheet(id: string): Promise<void> {
  const res = await postJson<{ id: string }>(`/api/sheets/${encodeURIComponent(id)}/load`, {}, session.user);
  session.sheet = res.id;
}
