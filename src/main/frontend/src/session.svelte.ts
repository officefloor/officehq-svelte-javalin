// The signed-in user and the active sheet, shared across the app.
//
//   import { session } from './session.svelte';
//   session.user    // '' until someone signs in
//   session.sheet   // '' until a sheet is loaded
//   session.today   // the loaded sheet's today (yyyy-MM-dd): every date decision and default
//                   // date uses it, never the real clock

export const session = $state({ user: '', sheet: '', today: '' });

/** Headers that carry the signed-in user to the server. */
export function userHeaders(): Record<string, string> {
  return { 'X-User': session.user };
}
