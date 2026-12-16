// Who is signed in and which sheet is active, shared by every component.
import { postJson } from './api/http';

export const session = $state<{ user: string | null; sheet: string | null }>({ user: null, sheet: null });

/** Sign in by name; there is no password. */
export function signIn(name: string): void {
  const user = name.trim();
  if (!user) throw new Error('Enter a name to sign in.');
  session.user = user;
  session.sheet = null;
}

/** Load a sheet by id; an id never used before starts an empty sheet. */
export async function loadSheet(id: string): Promise<void> {
  const sheet = id.trim();
  if (!sheet) throw new Error('Enter a sheet id.');
  const res = await postJson<{ id: string }>(`/api/sheets/${encodeURIComponent(sheet)}/load`, {});
  session.sheet = res.id;
}
