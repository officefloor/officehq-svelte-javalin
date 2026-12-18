// The active sheet's parent sheet, shared across the app: a grade with no rate of its own in force
// on a date takes its parent's (then its parent's parent's, up to three levels up).
//
//   import { parentSheet } from './state/parent.svelte';
//   parentSheet.id   // the parent sheet's id, or null for none; set whenever the sheet's settings are
//                    // read or saved (the rates are re-read when it changes)

export const parentSheet = $state<{ id: string | null }>({ id: null });
