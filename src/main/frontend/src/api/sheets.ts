import { getJson, postJson } from './http';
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
  /** The sheet's cap (two decimals): the most a person's due-total plus their cut total can be; blank for none. */
  cap: string;
  /** Every value recorded for the dated settings (floor, late percent, terms, clerk limit, cap), by key. */
  dated: DatedValues;
  /** Whether a steward has archived the sheet: it stays visible and every change is refused. */
  archived: boolean;
  /** The number of the sheet's last bulk settle batch; 0 when there has been none. */
  lastBatch: number;
  /** The id of the sheet's parent sheet; blank for none. */
  parent: string;
  /** The month (1 to 12) the sheet's fiscal year starts in; 1 unless set. */
  fiscalStartMonth: number;
  /** The review SLA in days: a REVIEW claim whose review day plus it is before the sheet's today is review-late; blank for none. */
  reviewSla: string;
  /** The pending SLA in days: a PENDING claim whose pending day plus it is before the sheet's today is pending-late; blank for none. */
  pendingSla: string;
  /** The mid score threshold, a whole number; blank while unset. */
  scoreMid: string;
  /** The high score threshold, a whole number; blank while unset. */
  scoreHigh: string;
  /** The sheet's real today (YYYY-MM-DD): `today` is the preview date while the screen sets one. */
  sheetToday: string;
  /** The sheet's grades, in order: A, B and C, then each grade added to it, in the order added. */
  grades: string[];
  /** The from-date (YYYY-MM-DD; null for none) of each policy version, in the order made; their count is the current version. */
  policyVersions: (string | null)[];
}

/**
 * Load the sheet with this id; a never-used id starts an empty sheet, on the today of the sheet the
 * screen shows (`today`, blank for the real date).
 */
export function loadSheet(id: string, today = ''): Promise<Sheet> {
  return postJson<Sheet>(`/api/sheets/${encodeURIComponent(id)}/load`, { today });
}

/** Change the sheet's today. */
export function setSheetToday(id: string, today: string): Promise<Sheet> {
  return postJson<Sheet>(`/api/sheets/${encodeURIComponent(id)}/today`, { today });
}

/** Archive the sheet (a steward only): every change to it is refused from then on. */
export function archiveSheet(id: string): Promise<Sheet> {
  return postJson<Sheet>(`/api/sheets/${encodeURIComponent(id)}/archive`, {});
}

/** Clone the sheet to a never-used id (a steward only); answers the id it was cloned to. */
export function cloneSheet(id: string, to: string): Promise<{ to: string }> {
  return postJson<{ to: string }>(`/api/sheets/${encodeURIComponent(id)}/clone`, { to });
}

/** The figures of a sheet's descendants (the sheets below it, at any depth), the sheet itself left out. */
export interface DescendantFigures {
  /** How many descendants there are. */
  sheets: number;
  /** Everyone on the descendants (retired people included). */
  peopleCount: number;
  /** Each descendant's due-total as that sheet shows it, added up (two decimals). */
  dueTotal: string;
  /** Each descendant's overdue-total as that sheet shows it, added up (two decimals). */
  overdueTotal: string;
  /** The sheet's own figures, taken the same way. */
  own: { peopleCount: number; dueTotal: string; overdueTotal: string };
  /** Per grade, the due-totals of the descendants' people on it (retired people left out), added up (two decimals). */
  gradeDueTotals: Record<string, string>;
  /** Per status, how many of the descendants' claims are in it. */
  statusCounts: Record<string, number>;
  /** How many of the descendants' claims that count are overdue, as each sheet's rollup counts them. */
  overdueCount: number;
  /** Over the whole tree (the sheet and its descendants): the people, each counted once (people whose
   *  names or aliases match, as names are compared, are one), and the due-total and overdue-total
   *  trimmed once over every person of the tree (two decimals). */
  tree: { peopleCount: number; dueTotal: string; overdueTotal: string; settledTotal: string; openTotal: string; cutTotal: string };
}

/** The figures of the sheet's descendants: as the store holds them now, or, while an as-of date is
 *  set, each as it stood at the end of that day (with that date as its today). */
export function loadDescendantFigures(id: string): Promise<DescendantFigures> {
  return getJson<DescendantFigures>(`/api/sheets/${encodeURIComponent(id)}/descendants`);
}

/** A person found by a tree search. */
export interface TreeSearchHit {
  /** The id of the sheet the person is on. */
  sheet: string;
  id: number;
  name: string;
  /** The person's grade in force on their sheet's today. */
  grade: string;
  /** The person's due-total as their sheet shows it (two decimals), or "n/a". */
  dueTotal: string;
}

/**
 * Every person over the sheet and every other sheet of its tree whose name or an alias contains the
 * text (case ignored): the sheet's own people first in list order, then the other sheets' by sheet id.
 */
export function searchTree(id: string, text: string): Promise<TreeSearchHit[]> {
  return getJson<TreeSearchHit[]>(`/api/sheets/${encodeURIComponent(id)}/search?q=${encodeURIComponent(text)}`);
}

/**
 * Every person over the sheet and every other sheet of its tree: the sheet's own people first in list
 * order, then the other sheets' by sheet id.
 */
export function listTreePeople(id: string): Promise<TreeSearchHit[]> {
  return getJson<TreeSearchHit[]>(`/api/sheets/${encodeURIComponent(id)}/tree-people`);
}

/** One group of a person's duplicate claims: two or more of the same date and amount. */
export interface DuplicateClaims {
  personId: number;
  name: string;
  /** YYYY-MM-DD. */
  date: string;
  /** Two decimals. */
  amount: string;
  count: number;
}

/**
 * The sheet's duplicate claims (VOID and DELETED left out): people in list order, then by date,
 * then by amount.
 */
export function listDuplicates(id: string): Promise<DuplicateClaims[]> {
  return getJson<DuplicateClaims[]>(`/api/sheets/${encodeURIComponent(id)}/duplicates`);
}

/** A sheet's summary due-total per grade (two decimals), as that sheet's summary shows it;
 *  `exists` is false (and no figures) for a sheet that was never started. */
export interface GradeDues {
  exists: boolean;
  gradeDueTotals: Record<string, string>;
}

/** A sheet's summary due-total per grade, read without starting the sheet. */
export function loadGradeDues(id: string): Promise<GradeDues> {
  return getJson<GradeDues>(`/api/sheets/${encodeURIComponent(id)}/grade-dues`);
}

/** One of the sheet's policy versions, as the policy viewer shows it. */
export interface PolicyVersion {
  /** Its number: versions are numbered from 1 in the order made. */
  version: number;
  /** The date it takes effect from (YYYY-MM-DD); blank for the start. */
  from: string;
  /** The policy setting it changed. */
  key: string;
  /** The value it set; blank for none. */
  value: string;
  /** How many claims it is the policy version of. */
  claims: number;
}

/** The sheet's policy versions, oldest first. */
export function listPolicyVersions(id: string): Promise<PolicyVersion[]> {
  return getJson<PolicyVersion[]>(`/api/sheets/${encodeURIComponent(id)}/policy-versions`);
}
