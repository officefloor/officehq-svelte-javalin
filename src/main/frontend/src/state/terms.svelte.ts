// The active sheet's terms, shared across the app: how many days after its date a claim is due by.
//
//   import { terms } from './state/terms.svelte';
//   terms.days   // the terms in days; set whenever the sheet's settings are read or saved

export const terms = $state({ days: 14 });
