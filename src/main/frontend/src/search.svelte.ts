// The tree search: the people, on the active sheet and every other sheet of its tree, whose name or an
// alias contains the typed text (case ignored), as each sheet shows them now.
import { getJson } from './api/http';

/** One person found: their sheet, name and due-total ("n/a" when none). */
export type Found = { sheet: string; name: string; dueTotal: string };

/** The people of `sheet`'s tree matching `text`: the sheet's own first in list order, then the others' by sheet id. */
export function searchTree(sheet: string, text: string): Promise<Found[]> {
  return getJson<Found[]>(`/api/sheets/${encodeURIComponent(sheet)}/search?text=${encodeURIComponent(text)}`);
}
