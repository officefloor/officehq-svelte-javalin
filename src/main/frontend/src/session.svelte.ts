// The signed-in user and the active sheet, shared across the app.
//
//   import { session } from './session.svelte';
//   session.user    // '' until someone signs in
//   session.sheet   // '' until a sheet is loaded
//   session.today   // the day every figure on this screen is shown at (yyyy-MM-dd): the loaded
//                   // sheet's today, or the preview date while one is set; never the real clock
//   session.realToday // the loaded sheet's today as the store holds it: every change and every
//                   // default date uses it, whatever the preview
//   session.archived // whether the loaded sheet is archived: every change on it is refused
//   session.asOf    // the as-of date this user's screen shows the sheet at ('' when none): while
//                   // set, every figure is as it stood at the end of that date, today is that
//                   // date, and every change is refused. It is this screen's own, kept across loads.
//   session.preview // the preview date this user's screen shows the figures at ('' when none):
//                   // while set, every figure is as if the sheet's today were that date, over the
//                   // sheet's current records; changes still go through on the real today. It is
//                   // this screen's own, kept across loads.

export const session = $state({ user: '', sheet: '', today: '', realToday: '', preview: '', archived: false, asOf: '' });

/** Headers that carry the signed-in user, and the as-of and preview dates their screen shows, to the server. */
export function userHeaders(): Record<string, string> {
  const headers: Record<string, string> = { 'X-User': session.user };
  if (session.asOf !== '') headers['X-As-Of'] = session.asOf;
  if (session.preview !== '') headers['X-Preview'] = session.preview;
  return headers;
}
