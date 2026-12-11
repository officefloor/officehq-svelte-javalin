import { postJson } from './http';
import type { DatedValues } from './settings';

export interface Sheet {
  id: string;
  /** The sheet's today (YYYY-MM-DD): every date decision and default date uses it. */
  today: string;
  /** The sheet's floor (two decimals) in force on its today: the least a claim's live due can be. */
  floor: string;
  /** The sheet's terms: the days after its date by which a claim is due. */
  terms: number;
  /** The sheet's late percent (two decimals). */
  latePct: string;
  /** The sheet's policy date (YYYY-MM-DD); blank for the sheet's today. */
  policyDate: string;
  /** The sheet's cap (two decimals): the most a person's due-total can be; blank for none. */
  cap: string;
  /** Every value recorded for the dated settings (floor, late percent, terms, clerk limit, cap), by key. */
  dated: DatedValues;
  /** Whether a steward has archived the sheet: it stays visible and every change is refused. */
  archived: boolean;
  /** The number of the sheet's last bulk settle batch; 0 when there has been none. */
  lastBatch: number;
  /** The id of the sheet's parent sheet; blank for none. */
  parent: string;
}

/** Load the sheet with this id; a never-used id starts an empty sheet. */
export function loadSheet(id: string): Promise<Sheet> {
  return postJson<Sheet>(`/api/sheets/${encodeURIComponent(id)}/load`, {});
}

/** Change the sheet's today. */
export function setSheetToday(id: string, today: string): Promise<Sheet> {
  return postJson<Sheet>(`/api/sheets/${encodeURIComponent(id)}/today`, { today });
}

/** Archive the sheet (a steward only): every change to it is refused from then on. */
export function archiveSheet(id: string): Promise<Sheet> {
  return postJson<Sheet>(`/api/sheets/${encodeURIComponent(id)}/archive`, {});
}
