// The signed-in user and the active sheet, shared by every component.
import { postJson } from '../api/http';

export const session = $state({ user: '', sheet: '' });

export async function signIn(name: string): Promise<void> {
  const res = await postJson<{ name: string }>('/api/signin', { name });
  session.user = res.name;
}

export async function loadSheet(id: string): Promise<void> {
  const res = await postJson<{ id: string }>(`/api/sheets/${encodeURIComponent(id)}/load`, {});
  session.sheet = res.id;
}
