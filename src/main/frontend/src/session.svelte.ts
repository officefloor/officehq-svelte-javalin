// The session: who is signed in and which sheet is active. Everything else is kept per sheet.
//
//   import { session } from './session.svelte';
//   session.user      // '' until signed in
//   session.sheetId   // '' until a sheet is loaded
//   session.today     // the active sheet's today (yyyy-mm-dd): use it, never the real clock,
//                     // for every date-dependent decision and default date
//   session.asof      // '' or the date this screen shows the sheet as of (yyyy-mm-dd); see viewToday()
//   session.preview   // '' or the date this screen previews as the sheet's today, over its current records

export const session = $state({ user: '', sheetId: '', today: '', asof: '', preview: '' });

/** The date every figure on the screen is worked out on: the as-of date while one is set, else the
 *  preview date while one is set, else the sheet's today. Changes always go by the sheet's today. */
export function viewToday(): string {
  return session.asof || session.preview || session.today;
}

/** Sign in by name (no password). */
export function signIn(name: string): void {
  session.user = name.trim();
}
