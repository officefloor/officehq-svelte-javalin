// The session: who is signed in and which sheet is active. Shared reactive state.
//
//   import { session } from './session.svelte';
//   session.user      // '' until someone signs in
//   session.sheetId   // '' until a sheet is loaded

export const session = $state({ user: '', sheetId: '' });
