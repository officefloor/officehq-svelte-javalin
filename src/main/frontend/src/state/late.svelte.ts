// The active sheet's late percent, shared across the app: the percent of its figure an overdue
// claim's due gains at each 30-day boundary past its due-by.
//
//   import { late } from './state/late.svelte';
//   late.pct   // the late percents by from-date (each 30-day boundary takes the one in force on it; 0.00
//              // before every from-date); set whenever the sheet's settings are read or saved
//   late.policyDate   // YYYY-MM-DD, or '' for none (then the sheet's today): a claim dated before it
//                     // rounds half up, one on or after it half to even
//   late.rounding   // the rounding modes by from-date ('' for none): a claim whose date has one in
//                   // force rounds by it, else by the policy date

import type { DatedValue } from '../api/rates';

export const late = $state({ pct: [] as DatedValue[], policyDate: '', rounding: [] as DatedValue[] });
