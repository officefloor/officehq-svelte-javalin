// The active sheet's late percent, shared across the app: the percent of its figure an overdue
// claim's due gains for every full 30 days it is overdue.
//
//   import { late } from './state/late.svelte';
//   late.pct   // the late percents by from-date (a claim takes the one in force on its date; 0.00
//              // before every from-date); set whenever the sheet's settings are read or saved
//   late.policyDate   // YYYY-MM-DD, or '' for none (then the sheet's today): a claim dated before it
//                     // rounds half up, one on or after it half to even

import type { DatedValue } from '../api/rates';

export const late = $state({ pct: [] as DatedValue[], policyDate: '' });
