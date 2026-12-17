// The session: who is signed in and which sheet is active. Everything else is kept per sheet.
//
//   import { session } from './session.svelte';
//   session.user      // '' until signed in
//   session.sheetId   // '' until a sheet is loaded
//   session.today     // the active sheet's today (yyyy-mm-dd): use it, never the real clock,
//                     // for every date-dependent decision and default date

export const session = $state({ user: '', sheetId: '', today: '' });

/** Sign in by name (no password). */
export function signIn(name: string): void {
  session.user = name.trim();
}
