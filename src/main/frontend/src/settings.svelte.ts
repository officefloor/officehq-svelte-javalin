// The active sheet's settings: the role each user name holds (a name with none is a clerk) and the
// clerk limit, the largest due a clerk may settle (two decimals as text; null means no limit), and the
// floor, the least a claim's live due can be (two decimals as text; it starts at 1.00), and the terms,
// the number of days after its date a claim is due by (whole days as text; they start at 14), and the
// late percent, what an overdue claim gains of its figure for every full 30 days overdue (two decimals
// as text; it starts at 0.00), and the policy date (YYYY-MM-DD; blank means the sheet's today): a claim
// dated before it rounds its live figures half up, one dated on or after it half to even, and the period
// numbering from (YYYY-MM-DD; blank means off): from it on, a claim opened is numbered within its period.
// The settings that carry a figure are dated: each is saved from a from-date, and what is kept here is
// the value in force on the sheet's today.
import { getJson, postJson } from './api/http';
import { session } from './session.svelte';
import type { Grade } from './people.svelte';

// A viewer sees every screen and figure and can change nothing: the server refuses each change by one.
// A restricted user sees on the people list only their own person (the one with their name) and the people of
// the crews that person leads or belongs to; every other figure is still over the whole sheet.
export type Role = 'clerk' | 'steward' | 'viewer' | 'restricted';
export const ROLES: Role[] = ['clerk', 'steward', 'viewer', 'restricted'];
/** The roles the permission matrix may name (a viewer may take no action). */
export const PERM_ROLE_NAMES: Role[] = ['clerk', 'steward'];

export type RoleRow = { user: string; role: Role };

/** A delegation of the steward role to `user` from `from` to `to` (inclusive, by the sheet's today), made by the steward `by`. */
export type Delegation = { user: string; from: string; to: string; by: string };

/** The actions of the permission matrix. */
export type PermAction = 'open' | 'settle' | 'void' | 'reassign' | 'close' | 'reopen' | 'today';
export const PERM_ACTIONS: PermAction[] = ['open', 'settle', 'void', 'reassign', 'close', 'reopen', 'today'];

/** The standing rule of each action: the roles that may take it while its entry is blank. */
export const PERM_DEFAULTS: Record<PermAction, string> = {
  open: 'clerk,steward', settle: 'clerk,steward', void: 'clerk,steward', reassign: 'steward', close: 'clerk,steward', reopen: 'steward', today: 'clerk,steward',
};

/** A permission entry the form accepts: a comma separated list of roles, or blank. */
export const PERM_ROLES = /^\s*(clerk|steward)\s*(,\s*(clerk|steward)\s*)*$/;

/** A dated setting's value from a date; `from` is null for the sheet's starting value (before every from-date). */
export type DatedValue = { from: string | null; value: string };

/** The floor a sheet starts with. */
export const DEFAULT_FLOOR = '1.00';

/** The terms a sheet starts with, in days. */
export const DEFAULT_TERMS = '14';

/** The late percent a sheet starts with. */
export const DEFAULT_LATE_PCT = '0.00';

/** Terms the form accepts: a whole number of days, 0 or more. */
export const DAYS = /^\d{1,4}$/;

export const settings = $state<{ sheet: string | null; clerkLimit: string | null; floor: string;
  /** The cap, the most a person's due-total can be (two decimals as text; null means none). */
  cap: string | null; terms: string; latePct: string; policyDate: string; periodNumberingFrom: string; roles: RoleRow[];
  /** The entry date (YYYY-MM-DD; blank means off): while set, the default date of a new claim. */
  entryDate: string;
  /** The pot (two decimals as text; null means none), not dated: a balanced pool's members each take a cut of it. */
  pot: string | null;
  /** The alert threshold (two decimals as text; null means off), not dated: a due-total crossing above it is alerted. */
  alertThreshold: string | null;
  /** The parent sheet's id (null means none), not dated: a grade with no rate in force on a date takes its parent's. */
  parent: string | null;
  /** The grace days (whole days as text; blank means off): when today changes, a period past its to-date plus them is closed. */
  graceDays: string;
  /** The escalation gap (whole days as text; blank means off): a reminder at least this long after the previous one escalates the claim. */
  escalateAfter: string;
  /** The score thresholds (whole numbers as text; blank means none), not dated: while both are set each person shows a band. */
  scoreMid: string;
  scoreHigh: string;
  /** The score log switch ('on', or blank: off), not dated: while on, changing the sheet's today audits each person's score. */
  scoreLog: string;
  /** The review SLA (whole days as text; blank means none), not dated: a REVIEW claim whose review day plus them is before the sheet's today is late. */
  reviewSla: string;
  /** The pending SLA (whole days as text; blank means none), not dated: a PENDING claim whose pending day plus them is before the sheet's today is late. */
  pendingSla: string;
  /** The maximum of OPEN and PENDING claims per person (blank: none; undated). */
  maxOpen: string;
  /** The proof kinds (a comma separated list of kinds; blank means none), not dated: a claim above the proof threshold
   *  needs at least one proof of each before it can be settled or approved. */
  proofKinds: string;
  /** The sheet's default grade as set (blank: none set, A applies). */
  defaultGrade: string;
  /** The fiscal year start month (1 to 12, as text; 1 unless set), not dated. */
  fiscalStartMonth: string;
  /** Each grade's own terms in days; a grade absent uses the sheet's terms. */
  gradeTerms: Partial<Record<Grade, string>>;
  /** Each grade's grace days in force on the sheet's today; a grade absent has none. */
  gradeGrace: Partial<Record<Grade, string>>;
  /** Each grade's grace days by from-date (a blank value: none): a claim takes those of its grade in force on its date. */
  gradeGraceDated: Partial<Record<Grade, DatedValue[]>>;
  /** The floor's and the late percent's values by from-date, starting value first: a claim takes those in force on its date. */
  floorDated: DatedValue[]; latePctDated: DatedValue[];
  /** The proof threshold in force on the sheet's today (two decimals as text; null means none), and its values by from-date. */
  proofThreshold: string | null; proofThresholdDated: DatedValue[];
  /** Each grade's own proof threshold in force on the sheet's today; a grade absent uses the sheet's. */
  gradeProofThreshold: Partial<Record<Grade, string>>;
  /** Each grade's own proof threshold by from-date (a blank value: none, the sheet's applies). */
  gradeProofThresholdDated: Partial<Record<Grade, DatedValue[]>>;
  /** Each grade's own clerk limit in force on the sheet's today; a grade absent uses the sheet's. */
  gradeClerkLimit: Partial<Record<Grade, string>>;
  /** The note threshold in force on the sheet's today (null means none), and its values by from-date. */
  noteThreshold: string | null; noteThresholdDated: DatedValue[];
  /** The review threshold in force on the sheet's today (null means none), and its values by from-date. */
  reviewThreshold: string | null; reviewThresholdDated: DatedValue[];
  /** The rounding mode in force on the sheet's today (null means none), and its values by from-date (a blank value: none):
   *  a claim whose rounding date has one in force rounds by it, otherwise by the policy date. */
  rounding: string | null; roundingDated: DatedValue[];
  /** The cap's values by from-date (a blank value: none): a person's cap is the one in force on the date of their latest claim that counts. */
  capDated: DatedValue[];
  /** The policy versions (the rounding, the floor, the cap, the terms, the late percent and the clerk limit are
   *  versioned together), in the order made: each one's from-date (null: none, it counts always). */
  policyVersions: (string | null)[];
  /** The policy versions, in the order made: each one's from-date (null: none), the setting changed and its value. */
  policyVersionLines: PolicyVersion[];
  /** The permission matrix entries set, by action (comma separated roles); an action absent keeps its standing rule. */
  permissions: Partial<Record<PermAction, string>>;
  /** The delegations of the steward role, in the order they were made. */
  delegations: Delegation[] }>({
  sheet: null,
  clerkLimit: null,
  floor: DEFAULT_FLOOR,
  cap: null,
  terms: DEFAULT_TERMS,
  latePct: DEFAULT_LATE_PCT,
  policyDate: '',
  periodNumberingFrom: '',
  entryDate: '',
  pot: null,
  alertThreshold: null,
  parent: null,
  graceDays: '',
  escalateAfter: '',
  scoreMid: '',
  scoreHigh: '',
  scoreLog: '',
  reviewSla: '',
  pendingSla: '',
  maxOpen: '',
  proofKinds: '',
  defaultGrade: '',
  fiscalStartMonth: '1',
  roles: [],
  gradeTerms: {},
  gradeGrace: {},
  gradeGraceDated: {},
  floorDated: [{ from: null, value: DEFAULT_FLOOR }],
  latePctDated: [{ from: null, value: DEFAULT_LATE_PCT }],
  proofThreshold: null,
  proofThresholdDated: [],
  gradeProofThreshold: {},
  gradeProofThresholdDated: {},
  gradeClerkLimit: {},
  noteThreshold: null,
  noteThresholdDated: [],
  reviewThreshold: null,
  reviewThresholdDated: [],
  rounding: null,
  roundingDated: [],
  capDated: [],
  policyVersions: [],
  policyVersionLines: [],
  permissions: {},
  delegations: [],
});

/** The value of `list` in force on `date`: the one with the latest from-date on or before it, else the starting value. */
function inForce(list: DatedValue[], date: string | null, fallback: string): string {
  let value = fallback;
  for (const d of list) {
    if (d.from === null || (date !== null && d.from <= date)) {
      value = d.value;
    }
  }
  return value;
}

/** The floor in force on `date` (a claim's date). */
export function floorOn(date: string | null): string {
  return inForce(settings.floorDated, date, DEFAULT_FLOOR);
}

/** The late percent in force on `date` (a claim's date). */
export function latePctOn(date: string | null): string {
  return inForce(settings.latePctDated, date, DEFAULT_LATE_PCT);
}

/** The grace days of `grade` in force on `date` (a claim's date), whole days; 0 for none. */
export function graceOn(grade: Grade, date: string | null): number {
  const v = inForce(settings.gradeGraceDated[grade] ?? [], date, '');
  return v === '' ? 0 : Number(v);
}

/**
 * The proof threshold in force on `date` (a claim's date) for a claim whose person's grade on that date is `grade`:
 * the grade's own threshold in force then when one is set, else the sheet's; null for none.
 */
export function proofThresholdOn(date: string | null, grade?: Grade): string | null {
  const own = grade === undefined ? '' : inForce(settings.gradeProofThresholdDated[grade] ?? [], date, '');
  if (own !== '') return own;
  const v = inForce(settings.proofThresholdDated, date, '');
  return v === '' ? null : v;
}

/** The cap in force on `date` (two decimals as text); null for none. */
export function capOn(date: string | null): string | null {
  const v = inForce(settings.capDated, date, '');
  return v === '' ? null : v;
}

/** A policy version: its from-date (null: none), the setting changed and its value. */
export type PolicyVersion = { from: string | null; key: string; value: string };

/** The current policy version: how many versions have been made. */
export function policyVersion(): number {
  return settings.policyVersions.length;
}

/** The policy version in force on `date` (a claim's date): the number of versions whose from-date is on or before
 *  it; a version with no from-date counts always. */
export function policyVersionOn(date: string | null): number {
  return settings.policyVersions.filter((from) => from === null || (date !== null && from <= date)).length;
}

/** The policy settings: every change to one of them is a new policy version. */
const POLICY_KEYS: string[] = ['rounding', 'floor', 'cap', 'terms', 'late-pct', 'clerk-limit'];

/** The note threshold in force on `date` (a claim's date); null for none. */
export function noteThresholdOn(date: string | null): string | null {
  const v = inForce(settings.noteThresholdDated, date, '');
  return v === '' ? null : v;
}

/** A clerk limit the form accepts: 0.00 or more, up to two decimals (or blank, for no limit). */
export const LIMIT = /^\d{1,10}(\.\d{1,2})?$/;

/** The values starting value first, then by from-date. */
function sortedByFrom(list: DatedValue[] | undefined, fallback: string): DatedValue[] {
  const all = list && list.length > 0 ? [...list] : [{ from: null, value: fallback }];
  return all.sort((a, b) => (a.from === null ? -1 : b.from === null ? 1 : a.from.localeCompare(b.from)));
}

/** Re-read the settings of `sheet` from the store; a reply for a sheet no longer active is dropped. */
export async function loadSettings(sheet: string): Promise<void> {
  if (settings.sheet !== sheet) {
    settings.sheet = sheet;
    settings.clerkLimit = null;
    settings.floor = DEFAULT_FLOOR;
    settings.cap = null;
    settings.terms = DEFAULT_TERMS;
    settings.latePct = DEFAULT_LATE_PCT;
    settings.policyDate = '';
    settings.periodNumberingFrom = '';
    settings.entryDate = '';
    settings.pot = null;
    settings.alertThreshold = null;
    settings.parent = null;
    settings.graceDays = '';
    settings.escalateAfter = '';
    settings.scoreMid = '';
    settings.scoreHigh = '';
    settings.scoreLog = '';
    settings.reviewSla = '';
    settings.pendingSla = '';
    settings.maxOpen = '';
    settings.proofKinds = '';
    settings.defaultGrade = '';
    settings.fiscalStartMonth = '1';
    settings.roles = [];
    settings.gradeTerms = {};
    settings.gradeGrace = {};
    settings.gradeGraceDated = {};
    settings.floorDated = [{ from: null, value: DEFAULT_FLOOR }];
    settings.latePctDated = [{ from: null, value: DEFAULT_LATE_PCT }];
    settings.proofThreshold = null;
    settings.proofThresholdDated = [];
    settings.gradeProofThreshold = {};
    settings.gradeProofThresholdDated = {};
    settings.gradeClerkLimit = {};
    settings.noteThreshold = null;
    settings.noteThresholdDated = [];
    settings.reviewThreshold = null;
    settings.reviewThresholdDated = [];
    settings.rounding = null;
    settings.roundingDated = [];
    settings.capDated = [];
    settings.policyVersions = [];
    settings.policyVersionLines = [];
    settings.permissions = {};
    settings.delegations = [];
  }
  const s = await getJson<{ clerkLimit: string | null; floor: string; cap: string | null; terms: string; latePct: string; policyDate: string; periodNumberingFrom: string; entryDate?: string | null; pot?: string | null; alertThreshold?: string | null; parent?: string | null; roles: RoleRow[]; gradeTerms: Partial<Record<Grade, string>>;
    gradeGrace?: Partial<Record<Grade, string>>; gradeGraceDated?: Partial<Record<Grade, DatedValue[]>>;
    floorDated: DatedValue[]; latePctDated: DatedValue[]; proofThreshold: string | null; proofThresholdDated: DatedValue[];
    rounding?: string | null; roundingDated?: DatedValue[]; capDated?: DatedValue[]; policyVersions?: (string | null)[]; policyVersionLines?: PolicyVersion[];
    permissions: Partial<Record<PermAction, string>>; graceDays: string | null; escalateAfter?: string | null; scoreMid?: string | null; scoreHigh?: string | null; scoreLog?: string | null; reviewSla?: string | null; pendingSla?: string | null; maxOpen?: string | null; proofKinds?: string | null; defaultGrade?: string | null; fiscalStartMonth?: string | null; delegations: Delegation[];
    noteThreshold: string | null; noteThresholdDated: DatedValue[]; reviewThreshold?: string | null; reviewThresholdDated?: DatedValue[];
    gradeProofThreshold?: Partial<Record<Grade, string>>; gradeProofThresholdDated?: Partial<Record<Grade, DatedValue[]>>;
    gradeClerkLimit?: Partial<Record<Grade, string>> }>(
    `/api/sheets/${encodeURIComponent(sheet)}/settings`,
  );
  if (session.sheet === sheet) {
    settings.sheet = sheet;
    settings.clerkLimit = s.clerkLimit;
    settings.floor = s.floor;
    settings.cap = s.cap ?? null;
    settings.terms = s.terms;
    settings.latePct = s.latePct;
    settings.policyDate = s.policyDate ?? '';
    settings.periodNumberingFrom = s.periodNumberingFrom ?? '';
    settings.entryDate = s.entryDate ?? '';
    settings.pot = s.pot ?? null;
    settings.alertThreshold = s.alertThreshold ?? null;
    settings.parent = s.parent ?? null;
    settings.graceDays = s.graceDays ?? '';
    settings.escalateAfter = s.escalateAfter ?? '';
    settings.scoreMid = s.scoreMid ?? '';
    settings.scoreHigh = s.scoreHigh ?? '';
    settings.scoreLog = s.scoreLog ?? '';
    settings.reviewSla = s.reviewSla ?? '';
    settings.pendingSla = s.pendingSla ?? '';
    settings.maxOpen = s.maxOpen ?? '';
    settings.proofKinds = s.proofKinds ?? '';
    settings.defaultGrade = s.defaultGrade ?? '';
    settings.fiscalStartMonth = s.fiscalStartMonth ?? '1';
    settings.roles = s.roles;
    settings.gradeTerms = s.gradeTerms ?? {};
    settings.gradeGrace = s.gradeGrace ?? {};
    const graceDated: Partial<Record<Grade, DatedValue[]>> = {};
    for (const [g, list] of Object.entries(s.gradeGraceDated ?? {})) graceDated[g as Grade] = sortedByFrom(list, '');
    settings.gradeGraceDated = graceDated;
    settings.floorDated = sortedByFrom(s.floorDated, DEFAULT_FLOOR);
    settings.latePctDated = sortedByFrom(s.latePctDated, DEFAULT_LATE_PCT);
    settings.proofThreshold = s.proofThreshold ?? null;
    settings.proofThresholdDated = sortedByFrom(s.proofThresholdDated, '');
    settings.gradeProofThreshold = s.gradeProofThreshold ?? {};
    const proofDated: Partial<Record<Grade, DatedValue[]>> = {};
    for (const [g, list] of Object.entries(s.gradeProofThresholdDated ?? {})) proofDated[g as Grade] = sortedByFrom(list, '');
    settings.gradeProofThresholdDated = proofDated;
    settings.gradeClerkLimit = s.gradeClerkLimit ?? {};
    settings.noteThreshold = s.noteThreshold ?? null;
    settings.noteThresholdDated = sortedByFrom(s.noteThresholdDated, '');
    settings.reviewThreshold = s.reviewThreshold ?? null;
    settings.reviewThresholdDated = sortedByFrom(s.reviewThresholdDated ?? [], '');
    settings.rounding = s.rounding ?? null;
    settings.roundingDated = sortedByFrom(s.roundingDated, '');
    settings.capDated = sortedByFrom(s.capDated, '');
    settings.policyVersions = s.policyVersions ?? [];
    settings.policyVersionLines = s.policyVersionLines ?? [];
    settings.permissions = s.permissions ?? {};
    settings.delegations = s.delegations ?? [];
  }
}

/** Delegate the steward role to the user `name` from `from` to `to` (blank from: the sheet's today; blank to: the from-date). */
export async function delegate(name: string, from: string, to: string): Promise<void> {
  const sheet = session.sheet;
  const d = await postJson<Delegation>('/api/delegations', { sheet, user: session.user, name, from, to });
  if (settings.sheet !== sheet) return;
  settings.delegations = [...settings.delegations, d];
}

/** Assign `role` to the user `name` on the active sheet. */
export async function setRole(name: string, role: Role): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<RoleRow>('/api/roles', { sheet, user: session.user, name, role });
  if (settings.sheet !== sheet) return;
  settings.roles = [...settings.roles.filter((x) => x.user !== r.user), r].sort((a, b) => a.user.localeCompare(b.user));
}

/** A dated setting's key: the clerk limit, the floor, the cap, the terms, a grade's terms and the late percent. */
export type DatedKey = 'clerk-limit' | 'floor' | 'cap' | 'terms' | 'late-pct' | 'proof-threshold' | 'note-threshold' | 'review-threshold' | 'rounding' | `terms-${Grade}` | `grace-${Grade}` | `proof-threshold-${Grade}` | `clerk-limit-${Grade}`;

/**
 * Save a dated setting's `value` from the date `from` (blank: the sheet's today), keeping the values
 * already recorded; then show the value now in force on the sheet's today (null: none).
 */
async function saveDated(key: DatedKey, value: string, from: string, saved?: (r: { value: string | null; from: string }) => void): Promise<string | null> {
  const r = await postJson<{ value: string | null; from: string; current: string | null }>('/api/settings', {
    sheet: session.sheet,
    user: session.user,
    key,
    value,
    from,
  });
  saved?.(r);
  // a policy setting makes a new policy version: re-read the versions and the dated values
  if (POLICY_KEYS.includes(key) && session.sheet) await loadSettings(session.sheet);
  return r.current ?? null;
}

/** Set the clerk limit (blank: no limit) from `from`. */
export async function setClerkLimit(value: string, from = ''): Promise<void> {
  const sheet = session.sheet;
  const current = await saveDated('clerk-limit', value, from);
  if (settings.sheet === sheet) settings.clerkLimit = current;
}

/** Set a grade's own clerk limit (blank: the grade uses the sheet's) from `from`. */
export async function setGradeClerkLimit(grade: Grade, value: string, from = ''): Promise<void> {
  const sheet = session.sheet;
  const current = await saveDated(`clerk-limit-${grade}`, value, from);
  if (settings.sheet !== sheet) return;
  const next = { ...settings.gradeClerkLimit };
  if (current === null || current === '') delete next[grade];
  else next[grade] = current;
  settings.gradeClerkLimit = next;
}

/** Set the proof threshold (blank: none) from `from`. */
export async function setProofThreshold(value: string, from = ''): Promise<void> {
  const sheet = session.sheet;
  const current = await saveDated('proof-threshold', value, from);
  if (settings.sheet === sheet) settings.proofThreshold = current;
}

/** Set a grade's own proof threshold (blank: the grade uses the sheet's) from `from`; the values by from-date are re-read so claims see it. */
export async function setGradeProofThreshold(grade: Grade, value: string, from = ''): Promise<void> {
  const sheet = session.sheet;
  const current = await saveDated(`proof-threshold-${grade}`, value, from);
  if (settings.sheet !== sheet) return;
  const next = { ...settings.gradeProofThreshold };
  if (current === null || current === '') delete next[grade];
  else next[grade] = current;
  settings.gradeProofThreshold = next;
  if (sheet) await loadSettings(sheet);
}

/** Set the note threshold (blank: none) from `from`; the values by from-date are re-read so claims see it. */
export async function setNoteThreshold(value: string, from = ''): Promise<void> {
  const sheet = session.sheet;
  const current = await saveDated('note-threshold', value, from);
  if (settings.sheet !== sheet) return;
  settings.noteThreshold = current;
  if (sheet) await loadSettings(sheet);
}

/** Set the review threshold (blank: none) from `from`: a claim whose due is above the one in force on its date
 *  goes to REVIEW when opened. */
export async function setReviewThreshold(value: string, from = ''): Promise<void> {
  const sheet = session.sheet;
  const current = await saveDated('review-threshold', value, from);
  if (settings.sheet !== sheet) return;
  settings.reviewThreshold = current;
  if (sheet) await loadSettings(sheet);
}

/** A rounding mode the form accepts (or blank, for none). */
export const ROUNDING = /^(half-up|half-even)$/;

/** Set the rounding mode (blank: none) from `from`; the values by from-date are re-read so claims round by it. */
export async function setRounding(value: string, from = ''): Promise<void> {
  const sheet = session.sheet;
  const current = await saveDated('rounding', value, from);
  if (settings.sheet !== sheet) return;
  settings.rounding = current;
  if (sheet) await loadSettings(sheet);
}

/** The rounding mode in force on `date` (a claim's rounding date); null when none. */
export function roundingOn(date: string | null): 'half-up' | 'half-even' | null {
  const v = inForce(settings.roundingDated, date, '');
  return v === 'half-up' || v === 'half-even' ? v : null;
}

/** Set the floor, the least a claim's live due can be, from `from`. */
export async function setFloor(value: string, from = ''): Promise<void> {
  const sheet = session.sheet;
  const current = await saveDated('floor', value, from);
  if (settings.sheet === sheet) settings.floor = current ?? DEFAULT_FLOOR;
}

/** Set the cap, the most a person's due-total can be (blank: none), from `from`. */
export async function setCap(value: string, from = ''): Promise<void> {
  const sheet = session.sheet;
  const current = await saveDated('cap', value, from);
  if (settings.sheet === sheet) settings.cap = current;
}

/** Set the terms, the number of days after its date a claim is due by, from `from`. */
export async function setTerms(value: string, from = ''): Promise<void> {
  const sheet = session.sheet;
  const current = await saveDated('terms', value, from);
  if (settings.sheet === sheet) settings.terms = current ?? DEFAULT_TERMS;
}

/** Set a grade's own terms in days (blank: the grade uses the sheet's terms) from `from`. */
export async function setGradeTerms(grade: Grade, value: string, from = ''): Promise<void> {
  const sheet = session.sheet;
  const current = await saveDated(`terms-${grade}`, value, from);
  if (settings.sheet !== sheet) return;
  const next = { ...settings.gradeTerms };
  if (current === null || current === '') delete next[grade];
  else next[grade] = current;
  settings.gradeTerms = next;
}

/** Set a grade's grace days (blank: none) from `from`; the values by from-date are re-read so claims see them. */
export async function setGradeGrace(grade: Grade, value: string, from = ''): Promise<void> {
  const sheet = session.sheet;
  const current = await saveDated(`grace-${grade}`, value, from);
  if (settings.sheet !== sheet) return;
  const next = { ...settings.gradeGrace };
  if (current === null || current === '') delete next[grade];
  else next[grade] = current;
  settings.gradeGrace = next;
  if (sheet) await loadSettings(sheet);
}

/** Set the late percent from `from`: each full 30 days a claim is overdue, it gains the percent in force on that boundary date of its figure. */
export async function setLatePct(value: string, from = ''): Promise<void> {
  const sheet = session.sheet;
  const current = await saveDated('late-pct', value, from, (r) => {
    if (settings.sheet !== sheet) return;
    // each late charge takes the percent in force on its boundary date, so keep the series current
    const rest = settings.latePctDated.filter((e) => e.from !== r.from);
    settings.latePctDated = sortedByFrom([...rest, { from: r.from, value: r.value ?? DEFAULT_LATE_PCT }], DEFAULT_LATE_PCT);
  });
  if (settings.sheet === sheet) settings.latePct = current ?? DEFAULT_LATE_PCT;
}

/** A policy date the form accepts (or blank, for the sheet's today). */
export const POLICY_DATE = /^\d{4}-\d{2}-\d{2}$/;

/** Set the policy date (blank: the sheet's today), which decides how claims' live figures round. */
export async function setPolicyDate(value: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ value: string | null }>('/api/settings', { sheet, user: session.user, key: 'policy-date', value });
  if (settings.sheet === sheet) settings.policyDate = r.value ?? '';
}

/** Set the period numbering from (blank: off); from it on, claims opened are numbered within their period. */
export async function setPeriodNumberingFrom(value: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ value: string | null }>('/api/settings', { sheet, user: session.user, key: 'period-numbering-from', value });
  if (settings.sheet === sheet) settings.periodNumberingFrom = r.value ?? '';
}

/** Set the entry date (blank: off); while set, it is the default date of a new claim instead of the sheet's today. */
export async function setEntryDate(value: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ value: string | null }>('/api/settings', { sheet, user: session.user, key: 'entry-date', value });
  if (settings.sheet === sheet) settings.entryDate = r.value ?? '';
}

/** Set the pot (blank: none); it is not dated. */
export async function setPot(value: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ value: string | null }>('/api/settings', { sheet, user: session.user, key: 'pot', value });
  if (settings.sheet === sheet) settings.pot = r.value ? r.value : null;
}

/** Set the alert threshold (blank: off); it is not dated. */
export async function setAlertThreshold(value: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ value: string | null }>('/api/settings', { sheet, user: session.user, key: 'alert-threshold', value });
  if (settings.sheet === sheet) settings.alertThreshold = r.value ? r.value : null;
}

/** Set the parent sheet (blank: none); it is not dated. */
export async function setParent(value: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ value: string | null }>('/api/settings', { sheet, user: session.user, key: 'parent', value });
  if (settings.sheet === sheet) settings.parent = r.value ? r.value : null;
}

/** Set the grace days (blank: off); when the sheet's today changes, each open period past its to-date plus them is closed. */
export async function setGraceDays(value: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ current: string | null }>('/api/settings', { sheet, user: session.user, key: 'grace-days', value });
  if (settings.sheet === sheet) settings.graceDays = r.current ?? '';
}

/** Set the escalation gap (blank: off); a reminder at least that many days after the claim's previous one escalates it, once. */
export async function setEscalateAfter(value: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ current: string | null }>('/api/settings', { sheet, user: session.user, key: 'escalate-after', value });
  if (settings.sheet === sheet) settings.escalateAfter = r.current ?? '';
}

/** Set a score threshold (blank: none); while both are set each person shows a band. */
export async function setScoreThreshold(key: 'score-mid' | 'score-high', value: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ current: string | null }>('/api/settings', { sheet, user: session.user, key, value });
  if (settings.sheet === sheet) {
    if (key === 'score-mid') settings.scoreMid = r.current ?? '';
    else settings.scoreHigh = r.current ?? '';
  }
}

/** Set the score log switch ('on', or blank: off). */
export async function setScoreLog(value: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ current: string | null }>('/api/settings', { sheet, user: session.user, key: 'score-log', value });
  if (settings.sheet === sheet) settings.scoreLog = r.current ?? '';
}

/** Set the review SLA in days (blank: none); a REVIEW claim whose review day plus them is before the sheet's today is late. */
export async function setReviewSla(value: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ current: string | null }>('/api/settings', { sheet, user: session.user, key: 'review-sla', value });
  if (settings.sheet === sheet) settings.reviewSla = r.current ?? '';
}

/** Set the pending SLA in days (blank: none); a PENDING claim whose pending day plus them is before the sheet's today is late. */
export async function setPendingSla(value: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ current: string | null }>('/api/settings', { sheet, user: session.user, key: 'pending-sla', value });
  if (settings.sheet === sheet) settings.pendingSla = r.current ?? '';
}

/** Set the maximum of OPEN and PENDING claims per person (blank: none); opening one more is refused. */
export async function setMaxOpen(value: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ current: string | null }>('/api/settings', { sheet, user: session.user, key: 'max-open', value });
  if (settings.sheet === sheet) settings.maxOpen = r.current ?? '';
}

/** The kinds a proof can be; a proof added with none chosen is the first. */
export const PROOF_KINDS = ['receipt', 'photo'] as const;
export type ProofKind = (typeof PROOF_KINDS)[number];

/** The sheet's proof kinds as a list (empty for none). */
export function proofKindList(): ProofKind[] {
  return settings.proofKinds === '' ? [] : (settings.proofKinds.split(',') as ProofKind[]);
}

/** Set the proof kinds (a comma separated list of receipt and photo; blank: none); refused (rejects) for any other kind. */
export async function setProofKinds(value: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ current: string | null }>('/api/settings', { sheet, user: session.user, key: 'proof-kinds', value });
  if (settings.sheet === sheet) settings.proofKinds = r.current ?? '';
}

/** Set the default grade (one of the grades; blank: A); refused (rejects) for anything else. */
export async function setDefaultGrade(value: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ current: string | null }>('/api/settings', { sheet, user: session.user, key: 'default-grade', value });
  if (settings.sheet === sheet) settings.defaultGrade = r.current ?? '';
}

/** Set the fiscal year start month (1 to 12); refused (rejects) for anything else. */
export async function setFiscalStartMonth(value: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ current: string | null }>('/api/settings', { sheet, user: session.user, key: 'fiscal-start-month', value });
  if (settings.sheet === sheet) settings.fiscalStartMonth = r.current ?? '1';
}

/** A fiscal year start month the form accepts: a whole month 1 to 12. */
export const MONTH = /^(0?[1-9]|1[0-2])$/;

/** The name of the fiscal year `date` (YYYY-MM-DD) falls in, FY<yyyy> by the calendar year of its first
 *  day, for a fiscal year starting in month `start` (1 to 12). */
export function fiscalYearOf(date: string, start: number): string {
  const year = Number(date.slice(0, 4));
  const month = Number(date.slice(5, 7));
  return `FY${month >= start ? year : year - 1}`;
}

/** Set the permission matrix entry of `action`: the comma separated roles that may take it (blank: its standing rule). */
export async function setPermission(action: PermAction, value: string): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ current: string | null }>('/api/settings', { sheet, user: session.user, key: `perm-${action}`, value });
  if (settings.sheet !== sheet) return;
  const next = { ...settings.permissions };
  if (r.current === null || r.current === '') delete next[action];
  else next[action] = r.current;
  settings.permissions = next;
}
