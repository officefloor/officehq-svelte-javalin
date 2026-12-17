// The session: who is signed in and which sheet is active. Everything else is kept per sheet.
//
//   import { session } from './session.svelte';
//   session.user      // '' until signed in
//   session.sheetId   // '' until a sheet is loaded

export const session = $state({ user: '', sheetId: '' });

/** Sign in by name (no password). */
export function signIn(name: string): void {
  session.user = name.trim();
}
