// The active sheet's floor, shared across the app: the least a claim's live due can be.
//
//   import { floor } from './state/floor.svelte';
//   floor.cents   // the floor in cents; set whenever the sheet's settings are read or saved

export const floor = $state({ cents: 100 });
