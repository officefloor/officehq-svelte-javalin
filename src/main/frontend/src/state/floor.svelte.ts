// The active sheet's floor, shared across the app: the least a claim's live due can be.
//
//   import { floor } from './state/floor.svelte';
//   floor.dated   // the floors by from-date (a claim takes the one in force on its date; 1.00
//                 // before every from-date); set whenever the sheet's settings are read or saved

import type { DatedValue } from '../api/rates';

export const floor = $state({ dated: [] as DatedValue[] });
