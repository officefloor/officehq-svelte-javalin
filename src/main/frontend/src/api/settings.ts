import { getJson, postJson } from './http';
import type { Grade } from './people';
import type { DatedValue } from './rates';

/** A role a user name can have on a sheet; any name without one is a clerk. */
export type Role = 'clerk' | 'steward' | 'viewer' | 'restricted';

/** A viewer sees every screen and figure and may change nothing. A restricted user lists only its
 *  own person and the people of the crews that person leads or belongs to (every figure is still
 *  over the whole sheet); in every rule it is a clerk. */
export const ROLES: Role[] = ['clerk', 'steward', 'viewer', 'restricted'];

/** The actions of the permission matrix. */
export type PermAction = 'open' | 'settle' | 'void' | 'reassign' | 'close' | 'reopen' | 'today';

export const PERM_ACTIONS: PermAction[] = ['open', 'settle', 'void', 'reassign', 'close', 'reopen', 'today'];

/** The roles each action has by the standing rule, when its permission is blank. */
export const STANDING: Record<PermAction, string> = {
  open: 'clerk,steward', settle: 'clerk,steward', void: 'clerk,steward', close: 'clerk,steward',
  reassign: 'steward', reopen: 'steward', today: 'clerk,steward',
};

/** A permission as typed: a comma separated list of roles. */
/** The rounding modes a sheet may have in force. */
export type RoundingMode = 'half-up' | 'half-even';

export const ROUNDING_MODES: RoundingMode[] = ['half-up', 'half-even'];

export const PERM = /^\s*(clerk|steward)\s*(,\s*(clerk|steward)\s*)*$/;

export interface RoleRow {
  user: string;
  role: Role;
}

/** A sheet's settings: its clerk limit (two decimals; null for none), its floor (two decimals: the
 *  least a claim's live due can be), its terms (business days after its date a claim is due by) and the
 *  roles given to names; and its late percent. */
export interface Settings {
  clerkLimit: string | null;
  floor: string;
  terms: number;
  /** Two decimals: the percent of its figure an overdue claim's due gains per full 30 days overdue. */
  latePct: string;
  roles: RoleRow[];
  /** YYYY-MM-DD, or null for none (then the sheet's today): a claim dated before it rounds half up,
   *  one on or after it half to even. */
  policyDate: string | null;
  /** YYYY-MM-DD, or null for off: while the sheet's today is on or after it, a claim opened is
   *  numbered within its period (<period name>-<n>, or X-<n> in no period). */
  periodNumberingFrom: string | null;
  /** The grades' own terms in days, by grade; a grade left out uses the sheet's terms. */
  gradeTerms: Partial<Record<Grade, number>>;
  /** Two decimals, or null for none: the most a person's due-total can be. */
  cap: string | null;
  /** Every cap recorded, by from-date (a blank value: no cap); a person's cap is the one in force on
   *  the date of their latest claim that counts. */
  capDated: DatedValue[];
  /** Each policy version's from-date, in the order made (null: it counts always). The policy settings
   *  (rounding, floor, cap, terms, late percent, clerk limit) are versioned together: every save of
   *  one is a new version. */
  policyVersions: (string | null)[];
  /** Every floor recorded, by from-date (a claim takes the one in force on its date). */
  floorDated: DatedValue[];
  /** Every late percent recorded, by from-date (each 30-day boundary past a due-by takes the one in force on it). */
  latePctDated: DatedValue[];
  /** Two decimals, or null for none: the proof threshold in force on the sheet's today (a claim
   *  whose due is above the one in force on its date needs a proof to be settled or approved). */
  proofThreshold: string | null;
  /** Two decimals, or null for none: the note threshold in force on the sheet's today (a claim
   *  whose due is above the one in force on its date cannot be opened with an empty note). */
  noteThreshold: string | null;
  /** Two decimals, or null for none: the review threshold in force on the sheet's today (a claim
   *  whose due is above the one in force on its date goes to REVIEW when opened instead of OPEN). */
  reviewThreshold: string | null;
  /** The roles that may take each action, comma separated, by action; an action left out keeps
   *  the standing rule (see STANDING). Not dated. */
  permissions: Partial<Record<PermAction, string>>;
  /** A whole number of days, or null for off: when the sheet's today is changed, every open period
   *  whose to-date plus them is before the new today is closed. Not dated. */
  graceDays: number | null;
  /** A whole number of days, or null for off: reminding a claim whose previous reminder was at least
   *  that many days before the sheet's today escalates it (ESCALATE, once per claim). Not dated. */
  escalateAfter: number | null;
  /** A whole number of days, or null for none: a REVIEW claim whose review day plus them is before
   *  the sheet's today is review-late. Not dated. */
  reviewSla: number | null;
  /** A whole number of days, or null for none: a PENDING claim whose pending day plus them is before
   *  the sheet's today is pending-late. Not dated. */
  pendingSla: number | null;
  /** A whole number, or null for none: opening a claim is refused while its person already has
   *  that many OPEN or PENDING claims. Not dated. */
  maxOpen: number | null;
  /** Whole numbers, or null for none: while both are set each person shows a score band (see
   *  bandOf). Not dated. */
  scoreMid: number | null;
  scoreHigh: number | null;
  /** The score log switch: on, or null when off. */
  scoreLog: string | null;
  /** The proof kinds, comma separated ('' for none): while set, a claim above the proof threshold
   *  needs at least one proof of each listed kind before it can be settled or approved. Not dated. */
  proofKinds: string;
  /** A, B or C, or null for none (a new person from the quick-add bar or an imported line with a
   *  blank grade takes A). Not dated. */
  defaultGrade: string | null;
  /** YYYY-MM-DD, or null for off: while set, the default date of a new claim (the claim form, the
   *  quick-add bar, a pasted line with a blank date and a correction) instead of the sheet's today. Not dated. */
  entryDate: string | null;
  /** Two decimals, or null for none: the pot a balanced pool's members share out as cuts. Not dated. */
  pot: string | null;
  /** The id of the parent sheet, or null for none: a grade with no rate of its own in force on a date
   *  takes the parent's, then the parent's parent's, up to three levels up. Not dated. */
  parent: string | null;
  /** The month, 1 to 12, the sheet's fiscal year starts on the first of (1 unless set). Not dated. */
  fiscalStartMonth: number;
  /** Two decimals, or null for off: a change that takes a person's due-total from at or below it
   *  to above it is audited with an ALERT line. Not dated. */
  alertThreshold: string | null;
  /** The rounding mode in force on the sheet's today (half-up or half-even), or null for none. */
  rounding: RoundingMode | null;
  /** Every rounding mode recorded, by from-date ('' for none: a claim then rounds by the policy date). */
  roundingDated: DatedValue[];
  /** The grades' grace days in force on the sheet's today, by grade; a grade left out has none. A
   *  claim whose person's grade on its date has a grace in force on its date is overdue only once
   *  its due-by plus them is past. Dated. */
  gradeGrace: Partial<Record<Grade, number>>;
  /** The grades' own proof thresholds in force on the sheet's today (two decimals), by grade; a
   *  grade left out has none and uses the sheet's. A claim takes its person's grade's (the grade on
   *  its date) in force on its date when there is one, else the sheet's. Dated. */
  gradeProofThreshold: Partial<Record<Grade, string>>;
  /** The grades' own clerk limits in force on the sheet's today (two decimals), by grade; a grade
   *  left out has none and uses the sheet's. A clerk's settle takes the limit of its person's grade
   *  (the grade on the sheet's today) when there is one, else the sheet's. Dated. */
  gradeClerkLimit: Partial<Record<Grade, string>>;
}

/** An amount of 0.00 or more with up to two decimals. */
export const LIMIT = /^\d{1,10}(\.\d{1,2})?$/;

/** A whole number of days, 0 or more. */
export const DAYS = /^\d{1,5}$/;
/** A whole number, which may be negative (a score threshold). */
export const WHOLE = /^-?\d{1,9}$/;

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}`;
}

export function getSettings(sheet: string): Promise<Settings> {
  return getJson<Settings>(`${base(sheet)}/settings`);
}

/** A policy version as shown: its number, its from-date (null: it counts always), the setting saved
 *  with it and its value, the number of the sheet's claims whose policy version it is, and the due
 *  of those of them that count in the live totals, added up (two decimals). */
export interface PolicyVersion {
  version: number;
  from: string | null;
  key: string;
  value: string;
  claims: number;
  dueTotal: string;
}

/** The sheet's policy versions, oldest first. */
export function getPolicyVersions(sheet: string): Promise<PolicyVersion[]> {
  return getJson<PolicyVersion[]>(`${base(sheet)}/policy-versions`);
}

/** The settings a save changes; a key left out stays as it is. A dated setting (all but the policy
 *  date and the period numbering from) is recorded from its from-date (YYYY-MM-DD; left out or
 *  blank: the sheet's today), keeping the values recorded from other dates. */
export interface SettingsChange {
  /** Blank: no limit. */
  clerkLimit?: string;
  /** Blank: the default 1.00. */
  floor?: string;
  /** Blank: the default 14 days. */
  terms?: string;
  /** Blank: the default 0.00. */
  latePct?: string;
  /** Blank: none (the sheet's today). */
  policyDate?: string;
  /** Blank: off. */
  periodNumberingFrom?: string;
  /** A grade's own terms in days; blank: none (the grade uses the sheet's terms). */
  gradeTerms?: Partial<Record<Grade, string>>;
  /** Blank: no cap. */
  cap?: string;
  clerkLimitFrom?: string;
  floorFrom?: string;
  termsFrom?: string;
  latePctFrom?: string;
  gradeTermsFrom?: Partial<Record<Grade, string>>;
  capFrom?: string;
  /** Blank: no proof threshold. */
  proofThreshold?: string;
  proofThresholdFrom?: string;
  /** Blank: no note threshold. */
  noteThreshold?: string;
  noteThresholdFrom?: string;
  /** Blank: no review threshold. */
  reviewThreshold?: string;
  reviewThresholdFrom?: string;
  /** The roles that may take an action, comma separated; blank: the standing rule. Not dated. */
  permissions?: Partial<Record<PermAction, string>>;
  /** A whole number of days; blank: off. Not dated. */
  graceDays?: string;
  /** The escalation gap, a whole number of days; blank: off. Not dated. */
  escalateAfter?: string;
  /** The review SLA, a whole number of days; blank: none. Not dated. */
  reviewSla?: string;
  /** The pending SLA, a whole number of days; blank: none. Not dated. */
  pendingSla?: string;
  /** The maximum of OPEN and PENDING claims per person, a whole number; blank: none. Not dated. */
  maxOpen?: string;
  /** The score thresholds, whole numbers (may be negative); blank: none. Not dated. */
  scoreMid?: string;
  scoreHigh?: string;
  scoreLog?: string;
  /** The proof kinds, comma separated, each receipt or photo; blank: none. Not dated. */
  proofKinds?: string;
  /** A, B or C; blank: none (A). Not dated. */
  defaultGrade?: string;
  /** YYYY-MM-DD; blank: off (a new claim is dated the sheet's today). Not dated. */
  entryDate?: string;
  /** An amount with up to two decimals; blank: none. Not dated. */
  pot?: string;
  /** A sheet id; blank: none. Not dated. */
  parent?: string;
  /** A month, 1 to 12; blank: 1. Not dated. */
  fiscalStartMonth?: string;
  /** An amount with up to two decimals; blank: off. Not dated. */
  alertThreshold?: string;
  /** half-up or half-even; blank: none (a claim rounds by the policy date). */
  rounding?: string;
  roundingFrom?: string;
  /** A grade's grace days; blank: none. */
  gradeGrace?: Partial<Record<Grade, string>>;
  gradeGraceFrom?: Partial<Record<Grade, string>>;
  /** A grade's own proof threshold; blank: none (the grade uses the sheet's). */
  gradeProofThreshold?: Partial<Record<Grade, string>>;
  gradeProofThresholdFrom?: Partial<Record<Grade, string>>;
  /** A grade's own clerk limit; blank: none (the grade uses the sheet's). */
  gradeClerkLimit?: Partial<Record<Grade, string>>;
  gradeClerkLimitFrom?: Partial<Record<Grade, string>>;
}

/** Save the settings in the change; answers the settings as they now are. */
export function saveSettings(sheet: string, change: SettingsChange): Promise<Settings> {
  return postJson<Settings>(`${base(sheet)}/settings`, change);
}

/** Give a user name a role; answers the settings as they now are. */
export function setRole(sheet: string, user: string, role: string): Promise<Settings> {
  return postJson<Settings>(`${base(sheet)}/roles`, { user, role });
}

/** The signed-in user's role on the sheet (a delegation in force counted); as it stood on the as-of date when one is shown. */
export async function getMyRole(sheet: string): Promise<Role> {
  return (await getJson<{ role: Role }>(`${base(sheet)}/role`)).role;
}

/** A person's score band: HIGH at or above the high threshold, MID at or above the mid one, else
 *  LOW; '' while either threshold is blank. */
export function bandOf(score: number, scoreMid: number | null, scoreHigh: number | null): '' | 'LOW' | 'MID' | 'HIGH' {
  if (scoreMid === null || scoreHigh === null) return '';
  if (score >= scoreHigh) return 'HIGH';
  if (score >= scoreMid) return 'MID';
  return 'LOW';
}
