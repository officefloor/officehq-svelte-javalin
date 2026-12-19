import { getJson } from './http';

/** One person found by the tree search. */
export interface SearchLine {
  sheet: string;
  name: string;
  /** Two decimals, or 'n/a' when the person has no due-total. */
  dueTotal: string;
}

/** Every person over the sheet and the other sheets of its tree whose name or an alias contains the
 *  text (case ignored): the sheet's people first in list order, then the other sheets' by sheet id. */
export function searchTree(sheet: string, text: string): Promise<SearchLine[]> {
  return getJson<SearchLine[]>(`/api/sheets/${encodeURIComponent(sheet)}/search?q=${encodeURIComponent(text)}`);
}
