// The active sheet's void reasons, shared across the app: while the list is not empty, a void must
// name one of them.
//
//   import { voidReasons } from './state/voidReasons.svelte';
//   voidReasons.list   // the reasons, in the order they were added; set whenever they are read or added

export const voidReasons = $state<{ list: string[] }>({ list: [] });
