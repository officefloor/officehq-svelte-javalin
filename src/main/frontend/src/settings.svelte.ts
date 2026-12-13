// The settings of the active sheet: the role of each user name, the clerk limit, the floor, the cap, the terms, the late percent, the policy date and the period numbering from-date. Shared reactive state.
import { getJson, postJson } from './api/http';
import { session } from './session.svelte';
import { loadPools } from './pools.svelte';
import { loadInheritedRates } from './rates.svelte';
import type { Grade } from './people.svelte';

export type Role = 'clerk' | 'steward' | 'viewer' | 'restricted';
/** The roles the permission matrix may name. */
export const ROLES: Role[] = ['clerk', 'steward'];
/** The roles a user name may be assigned: a viewer sees everything and may change nothing; a restricted user
 *  sees on the people list only the people of the crews they lead or belong to, and themselves. */
export const ASSIGNABLE_ROLES: Role[] = ['clerk', 'steward', 'viewer', 'restricted'];
export type RoleEntry = { user: string; role: Role };
/** A delegation of the steward role to `user` by the steward `by`, from `from` to `to` (yyyy-mm-dd, inclusive). */
export type Delegation = { id: number; user: string; from: string; to: string; by: string };

export const DEFAULT_FLOOR = '1.00';
export const DEFAULT_TERMS = 14;
export const DEFAULT_LATE_PCT = '0.00';

/** The terms each grade has of its own, in days; null when it uses the sheet's terms. */
export type GradeTerms = Record<Grade, number | null>;
const NO_GRADE_TERMS: GradeTerms = { A: null, B: null, C: null };

/** The grace days each grade has, in days; null when it has none. */
export type GradeGrace = Record<Grade, number | null>;
const NO_GRADE_GRACE: GradeGrace = { A: null, B: null, C: null };

/** The proof threshold each grade has of its own (two decimals); null when it follows the sheet's. */
export type GradeProofThreshold = Record<Grade, string | null>;
const NO_GRADE_PROOF_THRESHOLD: GradeProofThreshold = { A: null, B: null, C: null };

/** The clerk limit each grade has of its own (two decimals); null when it follows the sheet's. */
export type GradeClerkLimit = Record<Grade, string | null>;
const NO_GRADE_CLERK_LIMIT: GradeClerkLimit = { A: null, B: null, C: null };

/** The values recorded of a dated setting, oldest from-date first; a null value is one cleared (the starting value). */
export type DatedValues = { from: string; value: string | null }[];
type Dated = { floor: DatedValues; 'late-pct': DatedValues; rounding: DatedValues; cap: DatedValues; 'clerk-limit': DatedValues; 'grace-A': DatedValues; 'grace-B': DatedValues; 'grace-C': DatedValues };
const NO_DATED: Dated = { floor: [], 'late-pct': [], rounding: [], cap: [], 'clerk-limit': [], 'grace-A': [], 'grace-B': [], 'grace-C': [] };

/** A version of the sheet's policy (the rounding mode, the floor, the cap, the terms, the late percent and
 *  the clerk limit, versioned together): every change to one of them is a new version, numbered from 1 in
 *  the order made. `from` is the from-date the change was recorded from ('' for none: it counts always);
 *  `value` is the value the change set ('' for a cleared setting without a default). */
export type PolicyVersion = { version: number; key: string; from: string; value: string };

/** The actions of the permission matrix. */
export const PERM_ACTIONS = ['open', 'settle', 'void', 'reassign', 'close', 'reopen', 'today'] as const;
export type PermAction = (typeof PERM_ACTIONS)[number];
/** For each action, the roles that may take it as a comma separated list; '' keeps the standing rule
 *  (open, settle, void and close by clerk and steward; reassign and reopen by steward; today by anyone but a viewer). */
export type Permissions = Record<PermAction, string>;
const NO_PERMISSIONS: Permissions = { open: '', settle: '', void: '', reassign: '', close: '', reopen: '', today: '' };

type Saved = { permissions: Permissions; dated: Dated; policyVersions: PolicyVersion[];  clerkLimit: string | null; proofThreshold: string | null; noteThreshold: string | null; reviewThreshold: string | null; floor: string; cap: string | null; terms: number; gradeTerms: GradeTerms; gradeGrace: GradeGrace; gradeProofThreshold: GradeProofThreshold; gradeClerkLimit: GradeClerkLimit; latePct: string; rounding: string; policyDate: string; periodNumberingFrom: string; graceDays: string; escalateAfter: string; reviewSla: string; pendingSla: string; maxOpen: string; scoreMid: string; scoreHigh: string; scoreLog: string; fiscalStartMonth: string; entryDate: string; pot: string; alertThreshold: string; proofKinds: string; defaultGrade: string; parent: string };

/** Every value is the one in force on the sheet's today.
 *  `clerkLimit` is a two-decimal value, or null when there is no limit; `floor` is the two-decimal
 *  figure a claim's live due is at least (1.00 until it is set); `cap` is the two-decimal figure a person's
 *  due-total is at most, or null when there is none; `terms` is the number of business days (skipping weekends and holidays) after
 *  its date a claim is due by (14 until it is set), for a grade without terms of its own in `gradeTerms`; `gradeGrace` is the grace days of each grade (null: none); `gradeProofThreshold` is the proof threshold of each grade (null: it follows `proofThreshold`); `gradeClerkLimit` is the clerk limit of each grade (null: it follows `clerkLimit`), the one of a claim's person's grade counting; a claim's due-by is fixed when it is created; `latePct` is the two-decimal percent of its figure an
 *  overdue claim gains for every full 30 days overdue (0.00 until it is set); `policyDate` is the
 *  yyyy-mm-dd date before which a claim's live figures round half up (half to even on or after it),
 *  or '' when blank: then it is the sheet's today; `rounding` is the rounding mode in force (half-up or
 *  half-even; '' for none), which a claim with one in force on the date it rounds by rounds by instead; `periodNumberingFrom` is the yyyy-mm-dd date from
 *  which (while the sheet's today is on or after it) a claim opened is numbered within its period, or
 *  '' when off; `proofThreshold` is the two-decimal figure above which a claim's due needs a proof before
 *  it is settled or approved (the one in force on the claim's date counts), or null when there is none;
 *  `noteThreshold` likewise the figure above which a claim's due needs a note before it is opened;
 *  `reviewThreshold` likewise the figure above which a claim's due goes to REVIEW when opened;
 *  `entryDate` is the yyyy-mm-dd date a new claim takes when none is given (in place of the sheet's
 *  today), or '' when off. */
export const settings = $state({ sheet: '', clerkLimit: null as string | null, proofThreshold: null as string | null, noteThreshold: null as string | null, reviewThreshold: null as string | null, floor: DEFAULT_FLOOR, cap: null as string | null, terms: DEFAULT_TERMS, gradeTerms: { ...NO_GRADE_TERMS } as GradeTerms, gradeGrace: { ...NO_GRADE_GRACE } as GradeGrace, gradeProofThreshold: { ...NO_GRADE_PROOF_THRESHOLD } as GradeProofThreshold, gradeClerkLimit: { ...NO_GRADE_CLERK_LIMIT } as GradeClerkLimit, latePct: DEFAULT_LATE_PCT, rounding: '', policyDate: '', periodNumberingFrom: '', graceDays: '', escalateAfter: '', reviewSla: '', pendingSla: '', maxOpen: '', scoreMid: '', scoreHigh: '', scoreLog: '', fiscalStartMonth: '1', entryDate: '', pot: '', alertThreshold: '', proofKinds: '', defaultGrade: '', parent: '', dated: { ...NO_DATED } as Dated, policyVersions: [] as PolicyVersion[], permissions: { ...NO_PERMISSIONS } as Permissions, roles: [] as RoleEntry[], delegations: [] as Delegation[] });

/** The value of a dated setting in force on a date: the one with the latest from-date on or before it, else `start`. */
function inForceOn(values: DatedValues, date: string, start: string): string {
  let found: string | null = null;
  for (const v of values) if (v.from <= date) found = v.value;
  return found ?? start;
}

/** The floor in force on a date (a claim's: on its date). */
export function floorOn(date: string): string {
  return inForceOn(settings.dated.floor, date, DEFAULT_FLOOR);
}

/** The cap in force on a date (a person's: on the date of their latest claim that counts), or null when none is. */
export function capOn(date: string): string | null {
  const v = inForceOn(settings.dated.cap ?? [], date, '');
  return v === '' ? null : v;
}

/** The sheet's current policy version: how many policy versions have been made. */
export function policyVersion(): number {
  return settings.policyVersions.length;
}

/** The policy version in force on a date (a claim's: on its date): the number of versions whose
 *  from-date is on or before it, a version with no from-date counting always. */
export function policyVersionOn(date: string): number {
  return settings.policyVersions.filter((v) => v.from === '' || v.from <= date).length;
}

/** The rounding modes a sheet may set. */
export const ROUNDING_MODES = ['half-up', 'half-even'] as const;
export type RoundingMode = (typeof ROUNDING_MODES)[number];

/** The rounding mode in force on a date (a claim's: the date it rounds by), or '' when none is. */
export function roundingOn(date: string): RoundingMode | '' {
  return inForceOn(settings.dated.rounding ?? [], date, '') as RoundingMode | '';
}

/** The late percent in force on a date (a claim's: on its date). */
export function latePctOn(date: string): string {
  return inForceOn(settings.dated['late-pct'], date, DEFAULT_LATE_PCT);
}

/** The grace days of `grade` in force on a date (a claim's: on its date); 0 when it has none. */
export function graceOn(grade: Grade | undefined, date: string): number {
  if (grade === undefined) return 0;
  const v = inForceOn(settings.dated[`grace-${grade}`] ?? [], date, '');
  return v === '' ? 0 : Number(v);
}

/** A clerk limit as entered: 0.00 or more, with up to two decimals. */
export const LIMIT = /^\d{1,12}(\.\d{1,2})?$/;

/** Terms as entered: a whole number of days, 0 or more. */
export const DAYS = /^\d{1,4}$/;

/** A date as entered: yyyy-mm-dd. */
export const DATE = /^\d{4}-\d{2}-\d{2}$/;

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}`;
}

/** Re-read the settings of `sheet` from the store. A reply for a sheet no longer active is dropped. */
export async function loadSettings(sheet: string): Promise<void> {
  if (settings.sheet !== sheet) {
    settings.sheet = sheet;
    settings.clerkLimit = null;
    settings.proofThreshold = null;
    settings.noteThreshold = null;
    settings.reviewThreshold = null;
    settings.floor = DEFAULT_FLOOR;
    settings.cap = null;
    settings.terms = DEFAULT_TERMS;
    settings.gradeTerms = { ...NO_GRADE_TERMS };
    settings.gradeGrace = { ...NO_GRADE_GRACE };
    settings.gradeProofThreshold = { ...NO_GRADE_PROOF_THRESHOLD };
    settings.gradeClerkLimit = { ...NO_GRADE_CLERK_LIMIT };
    settings.latePct = DEFAULT_LATE_PCT;
    settings.rounding = '';
    settings.policyDate = '';
    settings.periodNumberingFrom = '';
    settings.graceDays = '';
    settings.escalateAfter = '';
    settings.reviewSla = '';
    settings.pendingSla = '';
    settings.maxOpen = '';
    settings.scoreMid = '';
    settings.scoreHigh = '';
    settings.scoreLog = '';
    settings.fiscalStartMonth = '1';
    settings.entryDate = '';
    settings.pot = '';
    settings.alertThreshold = '';
    settings.proofKinds = '';
    settings.defaultGrade = '';
    settings.parent = '';
    settings.dated = { ...NO_DATED };
    settings.policyVersions = [];
    settings.permissions = { ...NO_PERMISSIONS };
    settings.roles = [];
    settings.delegations = [];
  }
  if (!sheet) return;
  const s = await getJson<Saved & { roles: RoleEntry[]; delegations: Delegation[] }>(`${base(sheet)}/settings`);
  if (session.sheet === sheet) {
    settings.clerkLimit = s.clerkLimit;
    settings.proofThreshold = s.proofThreshold;
    settings.noteThreshold = s.noteThreshold;
    settings.reviewThreshold = s.reviewThreshold;
    settings.floor = s.floor;
    settings.cap = s.cap;
    settings.terms = s.terms;
    settings.gradeTerms = s.gradeTerms;
    settings.gradeGrace = s.gradeGrace;
    settings.gradeProofThreshold = s.gradeProofThreshold;
    settings.gradeClerkLimit = s.gradeClerkLimit;
    settings.latePct = s.latePct;
    settings.rounding = s.rounding;
    settings.policyDate = s.policyDate;
    settings.periodNumberingFrom = s.periodNumberingFrom;
    settings.graceDays = s.graceDays;
    settings.escalateAfter = s.escalateAfter ?? '';
    settings.reviewSla = s.reviewSla ?? '';
    settings.pendingSla = s.pendingSla ?? '';
    settings.maxOpen = s.maxOpen ?? '';
    settings.scoreMid = s.scoreMid ?? '';
    settings.scoreHigh = s.scoreHigh ?? '';
    settings.scoreLog = s.scoreLog ?? '';
    settings.fiscalStartMonth = s.fiscalStartMonth;
    settings.entryDate = s.entryDate;
    settings.pot = s.pot;
    settings.alertThreshold = s.alertThreshold;
    settings.proofKinds = s.proofKinds ?? '';
    settings.defaultGrade = s.defaultGrade ?? '';
    settings.parent = s.parent;
    settings.dated = s.dated;
    settings.policyVersions = s.policyVersions ?? [];
    settings.permissions = s.permissions;
    settings.roles = s.roles;
    settings.delegations = s.delegations;
  }
}

export async function setRole(user: string, role: Role): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<RoleEntry>(`${base(sheet)}/roles`, { user, role }, session.user);
  if (session.sheet === sheet) {
    settings.roles = [...settings.roles.filter((x) => x.user !== r.user), r].sort((a, b) => a.user.localeCompare(b.user));
  }
}

/** Whether the user is a viewer on the sheet's today: a viewer acting as a steward by a delegation in
 *  force today is not one (as the store decides). */
export function isViewer(user: string): boolean {
  const today = session.today;
  if (settings.delegations.some((d) => d.user === user && d.from <= today && today <= d.to)) return false;
  return settings.roles.some((r) => r.user === user && r.role === 'viewer');
}

/** Whether the user is restricted on the sheet's today: one with the restricted role and no
 *  delegation of the steward role in force (a delegated steward is a steward in every rule). */
export function isRestricted(user: string): boolean {
  const today = session.today;
  if (settings.delegations.some((d) => d.user === user && d.from <= today && today <= d.to)) return false;
  return settings.roles.some((r) => r.user === user && r.role === 'restricted');
}

/** Whether the user is a steward on the sheet's today (the as-of date when the sheet is shown as of
 *  one): one with the steward role, or acting as one by a delegation in force today (as the store decides). */
export function isSteward(user: string): boolean {
  const today = session.today;
  if (settings.delegations.some((d) => d.user === user && d.from <= today && today <= d.to)) return true;
  return settings.roles.some((r) => r.user === user && r.role === 'steward');
}

/** Delegates the steward role to `user` from `from` to `to` (blank from: the sheet's today; blank to: the from-date). */
export async function delegate(user: string, from: string, to: string): Promise<void> {
  const sheet = session.sheet;
  const list = await postJson<Delegation[]>(`${base(sheet)}/delegations`, { user, from, to }, session.user);
  if (session.sheet === sheet) settings.delegations = list;
}

/** The settings that carry a figure: each is recorded from a from-date (`<key>From`, blank: the sheet's today). */
export const DATED_KEYS = ['clerkLimit', 'clerk-limit-A', 'clerk-limit-B', 'clerk-limit-C', 'floor', 'cap', 'terms', 'terms-A', 'terms-B', 'terms-C', 'grace-A', 'grace-B', 'grace-C', 'latePct', 'proofThreshold', 'proof-threshold-A', 'proof-threshold-B', 'proof-threshold-C', 'noteThreshold', 'reviewThreshold', 'rounding'] as const;
export type DatedKey = (typeof DATED_KEYS)[number];

/** The settings a save carries; a dated one may carry its from-date as `<key>From`. */
export type SettingsValues = Partial<Record<DatedKey | `${DatedKey}From` | 'policyDate' | 'periodNumberingFrom' | 'graceDays' | 'escalateAfter' | 'reviewSla' | 'pendingSla' | 'maxOpen' | 'scoreMid' | 'scoreHigh' | 'scoreLog' | 'fiscalStartMonth' | 'entryDate' | 'pot' | 'alertThreshold' | 'proofKinds' | 'defaultGrade' | 'parent' | `perm-${PermAction}`, string>>;

/** Saves the settings given (each dated one from its from-date, blank: the sheet's today, replacing a value already recorded from that date): a blank clerk limit (of the sheet or of a grade), cap, proof, note or review threshold means none, a blank floor, terms or late percent the
 *  default, blank terms of a grade the sheet's terms, blank grace days of a grade none, a blank policy date the sheet's today, a blank period numbering from-date turns it off,
 *  blank grace days turn the closing of periods past them off, a blank entry date turns it off, a blank pot means none, a blank alert threshold turns alerts off, blank proof kinds ask for no proof of any kind. */
export async function saveSettings(values: SettingsValues): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<Saved>(`${base(sheet)}/settings`, values, session.user);
  if (session.sheet === sheet) {
    settings.clerkLimit = r.clerkLimit;
    settings.proofThreshold = r.proofThreshold;
    settings.noteThreshold = r.noteThreshold;
    settings.reviewThreshold = r.reviewThreshold;
    settings.floor = r.floor;
    settings.cap = r.cap;
    settings.terms = r.terms;
    settings.gradeTerms = r.gradeTerms;
    settings.gradeGrace = r.gradeGrace;
    settings.gradeProofThreshold = r.gradeProofThreshold;
    settings.gradeClerkLimit = r.gradeClerkLimit;
    settings.latePct = r.latePct;
    settings.rounding = r.rounding;
    settings.policyDate = r.policyDate;
    settings.periodNumberingFrom = r.periodNumberingFrom;
    settings.graceDays = r.graceDays;
    settings.escalateAfter = r.escalateAfter ?? '';
    settings.reviewSla = r.reviewSla ?? '';
    settings.pendingSla = r.pendingSla ?? '';
    settings.maxOpen = r.maxOpen ?? '';
    settings.scoreMid = r.scoreMid ?? '';
    settings.scoreHigh = r.scoreHigh ?? '';
    settings.scoreLog = r.scoreLog ?? '';
    settings.fiscalStartMonth = r.fiscalStartMonth;
    settings.entryDate = r.entryDate;
    settings.pot = r.pot;
    settings.alertThreshold = r.alertThreshold;
    settings.proofKinds = r.proofKinds ?? '';
    settings.defaultGrade = r.defaultGrade ?? '';
    settings.parent = r.parent;
    settings.dated = r.dated;
    settings.policyVersions = r.policyVersions ?? [];
    settings.permissions = r.permissions;
    // The pot moves the pools' cuts, which the store works out.
    if (values.pot !== undefined) await loadPools(sheet);
    // The parent's rates stand in for rates this sheet lacks.
    if (values.parent !== undefined) await loadInheritedRates(sheet);
  }
}

/** The fiscal year a date (yyyy-mm-dd) falls in, FY<yyyy>: named by the calendar year its first day
 *  (the 1st of the sheet's fiscal start month) falls in. */
export function fiscalYearOf(date: string): string {
  const year = Number(date.slice(0, 4));
  const month = Number(date.slice(5, 7));
  const start = Number(settings.fiscalStartMonth) || 1;
  return `FY${month >= start ? year : year - 1}`;
}
