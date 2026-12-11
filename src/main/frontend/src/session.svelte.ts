// The session: who is signed in and which sheet is active. Shared reactive state.
//
//   import { session } from './session.svelte';
//   session.user      // '' until someone signs in
//   session.sheetId   // '' until a sheet is loaded
//   session.today     // the loaded sheet's today (YYYY-MM-DD); use it, never the real clock
//   session.floor     // the loaded sheet's floor (two decimals): the least a claim's live due can be
//   session.terms     // the loaded sheet's terms: days after its date by which a claim is due
//   session.latePct   // the loaded sheet's late percent (two decimals): what an overdue claim's due
//                     // gains of its figure for every full 30 days it is overdue
//   session.policyDate // the loaded sheet's policy date (YYYY-MM-DD), '' for the sheet's today: a
//                     // claim dated before it rounds half up, on or after it half to even
//   session.cap       // the loaded sheet's cap (two decimals), '' for none: the most a person's due-total can be

export const session = $state({ user: '', sheetId: '', today: '', floor: '1.00', terms: 14, latePct: '0.00', policyDate: '', cap: '' });
