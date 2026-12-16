// The signed-in user and the active sheet, shared across the app.
//
//   import { session } from './session.svelte';
//   session.user    // '' until someone signs in
//   session.sheet   // '' until a sheet is loaded
//   session.today   // the loaded sheet's today (yyyy-MM-dd): every date decision and default
//                   // date uses it, never the real clock
//   session.archived // whether the loaded sheet is archived: every change on it is refused
//   session.asOf    // the as-of date this user's screen shows the sheet at ('' when none): while
//                   // set, every figure is as it stood at the end of that date, today is that
//                   // date, and every change is refused. It is this screen's own, kept across loads.

export const session = $state({ user: '', sheet: '', today: '', archived: false, asOf: '' });

/** Headers that carry the signed-in user, and the as-of date their screen shows, to the server. */
export function userHeaders(): Record<string, string> {
  return session.asOf === '' ? { 'X-User': session.user } : { 'X-User': session.user, 'X-As-Of': session.asOf };
}
