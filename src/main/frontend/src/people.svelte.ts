// The people on the loaded sheet, in the order they were added. Replaced whenever a sheet is
// loaded (re-read from the store) and updated in place by the person form.
//
//   import { people } from './people.svelte';
//   people.list   // Person[]

export type Grade = 'A' | 'B' | 'C';
export type Person = { id: number; name: string; grade: Grade };

export const people = $state({ list: [] as Person[] });
