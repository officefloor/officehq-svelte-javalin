// The session: who is signed in and which sheet is active. Shared reactive state.
//
//   import { session } from './session.svelte';
//   session.user      // '' until someone signs in
//   session.sheetId   // '' until a sheet is loaded
//   session.today     // the loaded sheet's today (YYYY-MM-DD); use it, never the real clock

export const session = $state({ user: '', sheetId: '', today: '' });
