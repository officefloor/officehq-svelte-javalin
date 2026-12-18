// The signed-in user and the active sheet, shared across the app.
//
//   import { session } from './state/session.svelte';
//   session.user    // '' until someone signs in
//   session.sheet   // '' until a sheet is loaded
//   session.today   // the active sheet's today (YYYY-MM-DD); use it, never the real clock

export const session = $state({ user: '', sheet: '', today: '' });

export function signIn(name: string): void {
  session.user = name.trim();
  session.sheet = '';
  session.today = '';
}
