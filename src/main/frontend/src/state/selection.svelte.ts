// The claims selected (by their checkboxes) for a bulk action, shared across the app.
//
//   import { selection } from './state/selection.svelte';
//   selection.ids   // the selected claims' ids; cleared once a bulk action is done

export const selection = $state({ ids: [] as number[] });

/** Selects or deselects a claim. */
export function select(id: number, on: boolean): void {
  const without = selection.ids.filter((x) => x !== id);
  selection.ids = on ? [...without, id] : without;
}
