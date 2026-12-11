// The session: who is signed in and which sheet is active. Shared reactive state.
//
//   import { session } from './session.svelte';
//   session.user      // '' until someone signs in
//   session.sheetId   // '' until a sheet is loaded
//   session.today     // the loaded sheet's today (YYYY-MM-DD); use it, never the real clock
//   session.floor     // the loaded sheet's floor (two decimals): the least a claim's live due can be
//   session.terms     // the loaded sheet's terms: days after its date by which a claim is due

export const session = $state({ user: '', sheetId: '', today: '', floor: '1.00', terms: 14 });
