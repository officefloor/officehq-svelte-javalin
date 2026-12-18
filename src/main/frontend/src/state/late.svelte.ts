// The active sheet's late percent, shared across the app: the percent of its figure an overdue
// claim's due gains for every full 30 days it is overdue.
//
//   import { late } from './state/late.svelte';
//   late.pct   // two decimals, e.g. "10.00"; set whenever the sheet's settings are read or saved

export const late = $state({ pct: '0.00' });
