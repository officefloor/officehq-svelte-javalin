// The signed-in user and the active sheet, shared across the app.
//
//   import { session } from './state/session.svelte';
//   session.user    // '' until someone signs in
//   session.sheet   // '' until a sheet is loaded

export const session = $state({ user: '', sheet: '' });

export function signIn(name: string): void {
  session.user = name.trim();
  session.sheet = '';
}
