// The active sheet's late percent, shared across the app: the percent of its figure an overdue
// claim's due gains for every full 30 days it is overdue.
//
//   import { late } from './state/late.svelte';
//   late.pct   // two decimals, e.g. "10.00"; set whenever the sheet's settings are read or saved
//   late.policyDate   // YYYY-MM-DD, or '' for none (then the sheet's today): a claim dated before it
//                     // rounds half up, one on or after it half to even

export const late = $state({ pct: '0.00', policyDate: '' });
