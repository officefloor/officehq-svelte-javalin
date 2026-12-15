// The signed-in user and the active sheet, shared by every part of the screen.
import { postJson } from './api/http';

export const session = $state<{ user: string | null; sheet: string | null }>({ user: null, sheet: null });

export async function signIn(name: string): Promise<void> {
  const res = await postJson<{ name: string }>('/api/signin', { name });
  session.user = res.name;
}

export async function loadSheet(id: string): Promise<void> {
  const res = await postJson<{ id: string }>('/api/sheets/load', { id, user: session.user });
  session.sheet = res.id;
}
