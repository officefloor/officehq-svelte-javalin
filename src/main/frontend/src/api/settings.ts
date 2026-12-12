import { getJson, postJson } from './http';
import type { Grade } from './people';

/**
 * clerk is every name's role unless it was set to steward, viewer (who can change nothing) or
 * restricted (who acts as a clerk but is listed only their own and their crews' people).
 */
export const ROLES = ['clerk', 'steward', 'viewer', 'restricted'] as const;
/** The roles a permission entry may list: a viewer may take no action. */
const PERM_ROLES: readonly string[] = ['clerk', 'steward'];
export type RoleName = (typeof ROLES)[number];

export interface Role {
  user: string;
  role: RoleName;
}

/** A value of a dated setting, recorded from a from-date; `value` null when recorded blank. */
export interface DatedValue {
  from: string;
  value: string | null;
}

/**
 * The values recorded for the dated settings, by key (floor, late-pct, terms, terms-A, terms-B,
 * terms-C, grace-A, grace-B, grace-C, clerk-limit, clerk-limit-A, clerk-limit-B, clerk-limit-C, cap, proof-threshold,
 * proof-threshold-A, proof-threshold-B, proof-threshold-C, note-threshold, rounding), each key's from oldest to newest.
 */
export type DatedValues = Record<string, DatedValue[]>;

/** The keys of the dated settings. */
export type DatedKey = 'clerk-limit' | `clerk-limit-${Grade}` | 'floor' | 'terms' | `terms-${Grade}` | `grace-${Grade}` | 'late-pct' | 'cap' | 'proof-threshold' | `proof-threshold-${Grade}` | 'note-threshold' | 'review-threshold' | 'rounding';

/** The sheet's starting values: in force before every from-date. The other keys start with none. */
const STARTING: Partial<Record<string, string>> = { floor: '1.00', 'late-pct': '0.00', terms: '14' };

/**
 * The value of `key` in force on `date` (YYYY-MM-DD): the one with the latest from-date on or
 * before it, else the sheet's starting value; null for none (no clerk limit or cap, or a grade
 * using the sheet's terms).
 */
export function settingOn(dated: DatedValues, key: string, date: string): string | null {
  let found: DatedValue | undefined;
  for (const v of dated[key] ?? []) {
    if (v.from <= date && (found === undefined || v.from > found.from)) found = v;
  }
  return found === undefined ? (STARTING[key] ?? null) : found.value;
}

/**
 * The policy version in force on `date` (YYYY-MM-DD): how many of the versions (their from-dates,
 * null for none) take effect on or before it; a version with no from-date counts always.
 */
export function policyVersionOn(versions: (string | null)[], date: string): number {
  return versions.filter((from) => from === null || from <= date).length;
}

export interface Settings {
  /** The clerk limit with two decimals; null: no limit. */
  clerkLimit: string | null;
  /** The floor with two decimals: the least a claim's live due can be. */
  floor: string;
  /** The terms: the days after its date by which a claim is due. */
  terms: number;
  /** The late percent with two decimals: what an overdue claim's due gains of its figure per full 30 days overdue. */
  latePct: string;
  /** The policy date (YYYY-MM-DD); blank for the sheet's today. */
  policyDate: string;
  /** Period numbering from (YYYY-MM-DD); blank: off. */
  periodNumberingFrom: string;
  /** The terms of the grades that have their own, by grade; any other grade uses `terms`. */
  gradeTerms: Partial<Record<Grade, number>>;
  /** The grace days of the grades that have them in force on the sheet's today, by grade. */
  gradeGrace: Partial<Record<Grade, number>>;
  /** The rounding mode in force on the sheet's today (half-up or half-even); blank: none. */
  rounding: string;
  /** The cap with two decimals: the most a person's due-total plus their cut total can be; blank: none. */
  cap: string;
  /** The proof threshold with two decimals in force on the sheet's today; blank: none. */
  proofThreshold: string;
  /** The note threshold with two decimals in force on the sheet's today; blank: none. */
  noteThreshold: string;
  /** The review threshold with two decimals in force on the sheet's today: a claim due above it goes to REVIEW when opened; blank: none. */
  reviewThreshold: string;
  /** The grace days: a whole number of days after a period's to-date before a change of today closes it; blank: off. */
  graceDays: string;
  /** The escalation gap: reminding a claim whose previous reminder was at least this many days before the sheet's today escalates it (once); blank: off. Not dated. */
  escalateAfter: string;
  /** The review SLA: a REVIEW claim whose review day plus this many days is before the sheet's today is review-late; blank: none. Not dated. */
  reviewSla: string;
  /** The pending SLA: a PENDING claim whose pending day plus this many days is before the sheet's today is pending-late; blank: none. Not dated. */
  pendingSla: string;
  /** The from-date (YYYY-MM-DD; null for none) of each policy version, in the order made; their count is the current version. */
  policyVersions: (string | null)[];
  /** The maximum of open claims per person: opening a claim is refused while its person has this many OPEN or PENDING; blank: none. Not dated. */
  maxOpen: string;
  /** The mid score threshold, a whole number: with the high one set, a person scoring at or above it is MID; blank: unset. Not dated. */
  scoreMid: string;
  /** The high score threshold, a whole number: with the mid one set, a person scoring at or above it is HIGH; blank: unset. Not dated. */
  scoreHigh: string;
  /** The score log switch: 'on' while each change of the sheet's today writes a SCORE line per person; blank: off. Not dated. */
  scoreLog: string;
  /** The proof kinds (receipt, photo), comma separated: a claim above the proof threshold needs a proof of each before it is settled or approved; blank: none. Not dated. */
  proofKinds: string;
  /** The default grade (A, B or C) a quick-added person and an import line with a blank grade get; blank: A. Not dated. */
  defaultGrade: string;
  /** The entry date (YYYY-MM-DD): while set, a new claim's default date in place of the sheet's today; blank: off. */
  entryDate: string;
  /** The pot with two decimals, shared out over each balanced pool's members; blank: none. Not dated. */
  pot: string;
  /** The alert threshold with two decimals: a person whose due-total crosses above it is alerted; blank: off. Not dated. */
  alertThreshold: string;
  /** The parent sheet's id, whose rates a grade takes when the sheet has none in force; blank: none. Not dated. */
  parent: string;
  /** The month (1 to 12) a fiscal year starts in; 1 unless set. Not dated. */
  fiscalStartMonth: number;
  /** The permission matrix: the roles (comma separated) set for an action, by action; an action not set keeps the standing rule. */
  permissions: Partial<Record<PermAction, string>>;
  /** Every value recorded for the dated settings, by key. */
  dated: DatedValues;
  /** The roles set on the sheet, by user name. */
  roles: Role[];
  /** The delegations of the steward role, in the order they were made. */
  delegations: Delegation[];
}

/** The actions of the permission matrix, in its order. */
export const PERM_ACTIONS = ['open', 'settle', 'void', 'reassign', 'close', 'reopen', 'today'] as const;
export type PermAction = (typeof PERM_ACTIONS)[number];

/** A permission entry: a comma separated list of roles (clerk, steward), or blank for the standing rule. */
export function isPermRoles(text: string): boolean {
  const t = text.trim();
  return t === '' || t.split(',').every((r) => PERM_ROLES.includes(r.trim()));
}

function base(sheetId: string): string {
  return `/api/sheets/${encodeURIComponent(sheetId)}`;
}

/** The rounding modes a sheet may have in force; blank is none. */
export const ROUNDING_MODES = ['half-up', 'half-even'] as const;

/** Whether `text` is a rounding mode, or blank for none. */
export function isRounding(text: string): boolean {
  const t = text.trim();
  return t === '' || (ROUNDING_MODES as readonly string[]).includes(t);
}

export function getSettings(sheetId: string): Promise<Settings> {
  return getJson<Settings>(`${base(sheetId)}/settings`);
}

/**
 * Save the settings sent (an absent one is left as it is); a blank clerk limit means no limit.
 * `from` is each dated setting's from-date by key; absent or blank: the sheet's today.
 */
export function saveSettings(sheetId: string, input: { clerkLimit?: string; floor?: string; terms?: string; latePct?: string; policyDate?: string; periodNumberingFrom?: string; cap?: string; proofThreshold?: string; noteThreshold?: string; reviewThreshold?: string; rounding?: string; graceDays?: string; escalateAfter?: string; reviewSla?: string; pendingSla?: string; maxOpen?: string; scoreMid?: string; scoreHigh?: string; scoreLog?: string; proofKinds?: string; defaultGrade?: string; entryDate?: string; pot?: string; alertThreshold?: string; parent?: string; fiscalStartMonth?: string; gradeTerms?: Partial<Record<Grade, string>>; gradeGrace?: Partial<Record<Grade, string>>; gradeProofThreshold?: Partial<Record<Grade, string>>; gradeClerkLimit?: Partial<Record<Grade, string>>; permissions?: Partial<Record<PermAction, string>>; from?: Partial<Record<DatedKey, string>> }): Promise<Settings> {
  return postJson<Settings>(`${base(sheetId)}/settings`, input);
}

/** Assign a role to a user name; refused unless the role is clerk, steward or viewer. */
export function setRole(sheetId: string, input: { user: string; role: string }): Promise<Role> {
  return postJson<Role>(`${base(sheetId)}/roles`, input);
}

/** A steward's delegation of the steward role to a user, from a from-date to a to-date inclusive. */
export interface Delegation {
  user: string;
  from: string;
  to: string;
  by: string;
}

/**
 * Delegate the steward role to a user from a from-date (blank: the sheet's today) to a to-date.
 * The store refuses anyone but a steward (403) and a to-date before the from-date (400).
 */
export function delegate(sheetId: string, input: { user: string; from: string; to: string }): Promise<Delegation> {
  return postJson<Delegation>(`${base(sheetId)}/delegations`, input);
}

export function isRole(text: string): text is RoleName {
  return (ROLES as readonly string[]).includes(text);
}

/** Terms: a whole number of days, 0 or more. */
/** A fiscal year start month: a whole number from 1 to 12. */
export function isMonth(text: string): boolean {
  const t = text.trim();
  return /^\d{1,2}$/.test(t) && Number(t) >= 1 && Number(t) <= 12;
}

/** The fiscal year (FY<yyyy>, by the calendar year its first day falls in) a date (YYYY-MM-DD) falls in,
 *  for a fiscal year starting on the first of `startMonth` (1 to 12). */
export function fiscalYear(date: string, startMonth: number): string {
  const year = Number(date.slice(0, 4));
  const month = Number(date.slice(5, 7));
  return `FY${month >= startMonth ? year : year - 1}`;
}

/** Whether the text is a score threshold: a whole number, which may be negative. */
export function isScoreThreshold(text: string): boolean {
  return /^-?\d{1,9}$/.test(text);
}

export function isTerms(text: string): boolean {
  return /^\d{1,4}$/.test(text.trim());
}

/** A date: YYYY-MM-DD, or blank (a policy date's blank is the sheet's today; period numbering's is off). */
export function isPolicyDate(text: string): boolean {
  const t = text.trim();
  if (t === '') return true;
  if (!/^\d{4}-\d{2}-\d{2}$/.test(t)) return false;
  const d = new Date(`${t}T00:00:00Z`);
  return !Number.isNaN(d.getTime()) && d.toISOString().slice(0, 10) === t;
}

/** An amount of 0.00 or more with at most two decimals. */
export function isLimit(text: string): boolean {
  return /^\d{1,13}(\.\d{1,2})?$/.test(text.trim());
}

/** The role the signed-in user acts in on the sheet (under an as-of date, the one they had then). */
export function loadMyRole(sheetId: string): Promise<{ role: RoleName }> {
  return getJson<{ role: RoleName }>(`/api/sheets/${encodeURIComponent(sheetId)}/my-role`);
}
