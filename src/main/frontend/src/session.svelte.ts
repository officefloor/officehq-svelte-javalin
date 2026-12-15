// The signed-in user and the active sheet, shared across the app.
//
//   import { session } from './session.svelte';
//   session.user    // '' until someone signs in
//   session.sheet   // '' until a sheet is loaded

export const session = $state({ user: '', sheet: '' });

/** Headers that carry the signed-in user to the server. */
export function userHeaders(): Record<string, string> {
  return { 'X-User': session.user };
}
