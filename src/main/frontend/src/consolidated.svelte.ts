// The consolidated figures of the active sheet's descendants: its children (the sheets naming it as their
// parent), their children and so on, each sheet's figures as that sheet shows them, added up. The screen
// adds the active sheet's own figures to these; a sheet with no children shows its own.
import { getJson } from './api/http';
import { session } from './session.svelte';

/** `own`: the active sheet's own figures as they stand now, which an as-of view consolidates (the
 *  consolidated figures are not dated); null until read. */
export type Descendants = {
  sheets: number; people: number; dueTotal: string; overdueTotal: string;
  own: { people: number; dueTotal: string; overdueTotal: string } | null;
};

const NONE: Descendants = { sheets: 0, people: 0, dueTotal: '0.00', overdueTotal: '0.00', own: null };

export const descendants = $state<{ sheet: string | null; figures: Descendants }>({ sheet: null, figures: NONE });

/** Re-read the figures of `sheet`'s descendants from the store; a reply for a sheet no longer active is dropped. */
export async function loadDescendants(sheet: string): Promise<void> {
  if (descendants.sheet !== sheet) {
    descendants.sheet = sheet;
    descendants.figures = NONE;
  }
  const figures = await getJson<Descendants>(`/api/sheets/${encodeURIComponent(sheet)}/descendants`);
  if (session.sheet === sheet) {
    descendants.sheet = sheet;
    descendants.figures = figures;
  }
}
