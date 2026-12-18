// The signed-in user and the active sheet, shared across the app.
//
//   import { session } from './state/session.svelte';
//   session.user    // '' until someone signs in
//   session.sheet   // '' until a sheet is loaded
//   session.today   // the active sheet's today (YYYY-MM-DD); use it, never the real clock
//   session.archived // whether the active sheet is archived: it then refuses every change
//   session.showRetired // whether retired people are listed; belongs to the screen, kept across sheet loads

export const session = $state({ user: '', sheet: '', today: '', archived: false, showRetired: false });

export function signIn(name: string): void {
  session.user = name.trim();
  session.sheet = '';
  session.today = '';
  session.archived = false;
}
