// The active sheet's cap, shared across the app: the most a person's due-total can be.
//
//   import { cap } from './state/cap.svelte';
//   cap.cents   // the cap in cents, or null for none; set whenever the sheet's settings are read or saved

export const cap = $state<{ cents: number | null }>({ cents: null });
