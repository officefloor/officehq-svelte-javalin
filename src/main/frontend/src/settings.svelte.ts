// The active sheet's settings (the figures below are those in force on the sheet's today when the
// settings were read; use the *On functions for a given date): the clerk limit (two decimals; null is no limit), the floor (two
// decimals, 1.00 unless set: a claim's live due is at least it), the terms (whole days, 14 unless
// set: a claim is due by the terms-th business day after its date), the late percent (two decimals, 0.00 unless set:
// an overdue claim's due gains it for every full 30 days overdue) and the role of each user name
// (clerk, the default for any name, steward, or viewer, who can change nothing). The policy date (blank: the sheet's today)
// decides how a claim's live figures round: before it half up, on or after it half to even.
import { getJson, postJson } from './api/http';
import { GRADES, type Grade } from './people.svelte';

// The settings that carry a figure are dated: each value is recorded from a from-date, and the
// value in force on a date is the one with the latest from-date on or before it; before every
// from-date, the sheet's starting value (floor 1.00, late percent 0.00, terms 14; none for the
// clerk limit, the cap and a grade's own terms). The policy date and period numbering are not dated.
export const DATED_KEYS = ['clerk-limit', 'floor', 'terms', 'terms-A', 'terms-B', 'terms-C', 'late-pct', 'cap', 'proof-threshold', 'note-threshold', 'grace-A', 'grace-B', 'grace-C', 'proof-threshold-A', 'proof-threshold-B', 'proof-threshold-C', 'rounding', 'review-threshold', 'clerk-limit-A', 'clerk-limit-B', 'clerk-limit-C'] as const;
export type DatedKey = (typeof DATED_KEYS)[number];
/** A value recorded from a date (YYYY-MM-DD); '' is a blank value. */
export type Dated = { from: string; value: string };

export type Role = { user: string; role: string };

// The permission matrix: for each action, the roles that may take it, as a comma separated list.
// A blank entry keeps the standing rule. Not dated.
export const PERMISSION_ACTIONS = ['open', 'settle', 'void', 'reassign', 'close', 'reopen', 'today'] as const;
export type PermissionAction = (typeof PERMISSION_ACTIONS)[number];
/** The standing rule for each action, used while its entry is blank. */
export const DEFAULT_PERMISSIONS: Record<PermissionAction, string> = {
  open: 'clerk,steward', settle: 'clerk,steward', void: 'clerk,steward', reassign: 'steward', close: 'clerk,steward', reopen: 'steward', today: 'clerk,steward',
};
const noPermissions = (): Record<PermissionAction, string> =>
  ({ open: '', settle: '', void: '', reassign: '', close: '', reopen: '', today: '' });
export type Settings = { clerkLimit: string | null; floor: string; terms: number; latePct: string; roles: Role[];
  /** The policy date set (YYYY-MM-DD); '' when blank, and the sheet's today is the policy date. */
  policyDate: string;
  /** Period numbering from (YYYY-MM-DD); '' when blank (off). */
  periodNumberingFrom: string;
  /** The grades' own terms (whole days), by grade; a grade not listed uses the sheet's terms. */
  gradeTerms: Partial<Record<Grade, number>>;
  /** The cap (two decimals): a person's due-total is at most the cap in force on the date of their
   *  latest claim that counts; '' when blank (none). */
  cap: string;
  /** The from-date of each policy version, in the order made ('' when it has none). The policy
   *  settings (rounding, floor, cap, terms, late percent, clerk limit) are versioned together: every
   *  change to one of them is a new version, numbered from 1. */
  policyVersions?: string[];
  /** Every value recorded for the dated settings, by key, oldest from-date first. */
  history: Partial<Record<DatedKey, Dated[]>>;
  /** The roles set for each action (comma separated); '' when blank (the standing rule). */
  permissions: Record<PermissionAction, string>;
  /** Grace days (whole days, not dated); '' when blank (off). When the sheet's today is changed, every
   *  open period whose to-date plus them is before the new today is closed. */
  graceDays: string;
  /** The entry date (YYYY-MM-DD, not dated); '' when blank (off). While set, it is the default date
   *  of a new claim in place of the sheet's today. */
  entryDate: string;
  /** The pot (two decimals, not dated); '' when blank (none). Each member of a balanced pool is
   *  shown a cut of it. */
  pot: string;
  /** The parent sheet's id (not dated); '' when none. A grade with no rate in force on a date takes
   *  the parent's rate, then the parent's parent's, up to three levels up. */
  parent: string;
  /** The fiscal year start month (1 to 12, 1 unless set; not dated). A fiscal year runs twelve
   *  months from it and is named FY<yyyy> by the calendar year its first day falls in. */
  fiscalStartMonth: number;
  /** The alert threshold (two decimals, not dated); '' when blank (off). A person whose due-total
   *  crosses from at or below it to above it is reported in the audit. */
  alertThreshold: string;
  /** The escalation gap (whole days, not dated); '' when blank (off). Reminding a claim whose previous
   *  reminder was at least that many days before the sheet's today escalates it, once per claim. */
  escalateAfter: string;
  /** The score thresholds (whole numbers, not dated); '' when blank. While both are set each person
   *  shows a band: HIGH at or above the high one, MID at or above the mid one, else LOW. */
  scoreMid: string;
  scoreHigh: string;
  /** The score log switch (not dated): 'on', or '' for off. While it is on, changing the sheet's
   *  today writes one SCORE line per person with their score on the day being left. */
  scoreLog: string;
  /** The maximum open claims per person (a whole number, not dated); '' when blank (none). Opening a
   *  claim is refused while its person already has that many OPEN or PENDING claims. */
  maxOpen: string;
  /** The review SLA (whole days, not dated); '' when blank (none). A REVIEW claim whose review day
   *  plus that many days is before the sheet's today is late. */
  reviewSla: string;
  /** The pending SLA in days; '' is blank: none. */
  pendingSla: string;
  /** The proof kinds (a comma separated list of receipt and photo, not dated); '' when blank (none).
   *  While set, a claim due above the proof threshold needs a proof of each listed kind to be
   *  settled or approved. */
  proofKinds: string;
  /** The default grade (one of the grades, not dated); '' when blank (A). The quick-add bar gives a
   *  new person it, and an import line with a blank grade takes it; changing it changes no one. */
  defaultGrade: string };

/** The kinds a proof can be; a proof added with none chosen is a receipt. */
export const PROOF_KINDS = ['receipt', 'photo'] as const;
export type ProofKind = (typeof PROOF_KINDS)[number];

export const ROLES = ['clerk', 'steward'] as const;
/** The roles a user name can be given: a viewer sees everything and can change nothing; a
 *  restricted user acts as a clerk but sees on the people list only their crews' people. */
export const ASSIGNABLE_ROLES = ['clerk', 'steward', 'viewer', 'restricted'] as const;

export const DEFAULT_FLOOR = '1.00';

export const DEFAULT_TERMS = 14;

export const DEFAULT_LATE_PCT = '0.00';

export const settings = $state<Settings>({ clerkLimit: null, floor: DEFAULT_FLOOR, terms: DEFAULT_TERMS, latePct: DEFAULT_LATE_PCT, roles: [], policyDate: '', periodNumberingFrom: '', gradeTerms: {}, cap: '', history: {}, permissions: noPermissions(), graceDays: '', entryDate: '', pot: '', parent: '', fiscalStartMonth: 1, alertThreshold: '', escalateAfter: '', scoreMid: '', scoreHigh: '', scoreLog: '', maxOpen: '', reviewSla: '', pendingSla: '', proofKinds: '', defaultGrade: '', policyVersions: [] });

const MONEY = /^(\d+(\.\d{1,2})?|\.\d{1,2})$/;
const DAYS = /^\d{1,5}$/;
const WHOLE = /^-?\d{1,9}$/;
const DATE = /^\d{4}-\d{2}-\d{2}$/;

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}`;
}

function apply(s: Settings): void {
  settings.clerkLimit = s.clerkLimit;
  settings.floor = s.floor;
  settings.terms = s.terms;
  settings.latePct = s.latePct;
  settings.roles = s.roles;
  settings.policyDate = s.policyDate ?? '';
  settings.periodNumberingFrom = s.periodNumberingFrom ?? '';
  settings.gradeTerms = s.gradeTerms ?? {};
  settings.cap = s.cap ?? '';
  settings.policyVersions = s.policyVersions ?? [];
  settings.history = s.history ?? {};
  settings.permissions = { ...noPermissions(), ...(s.permissions ?? {}) };
  settings.graceDays = s.graceDays ?? '';
  settings.entryDate = s.entryDate ?? '';
  settings.pot = s.pot ?? '';
  settings.parent = s.parent ?? '';
  settings.fiscalStartMonth = s.fiscalStartMonth ?? 1;
  settings.alertThreshold = s.alertThreshold ?? '';
  settings.escalateAfter = s.escalateAfter ?? '';
  settings.scoreMid = s.scoreMid ?? '';
  settings.scoreHigh = s.scoreHigh ?? '';
  settings.scoreLog = s.scoreLog ?? '';
  settings.maxOpen = s.maxOpen ?? '';
  settings.reviewSla = s.reviewSla ?? '';
  settings.pendingSla = s.pendingSla ?? '';
  settings.proofKinds = s.proofKinds ?? '';
  settings.defaultGrade = s.defaultGrade ?? '';
}

/** The fiscal year (FY<yyyy>) the date (YYYY-MM-DD) falls in, by the sheet's fiscal year start month. */
export function fiscalYearOf(date: string): string {
  const year = Number(date.slice(0, 4));
  const month = Number(date.slice(5, 7));
  return `FY${month >= settings.fiscalStartMonth ? year : year - 1}`;
}

/** The key's value in force on the date; '' when none is recorded on or before it, or it is blank. */
export function valueOn(key: DatedKey, date: string | null): string {
  if (date === null) return '';
  let best: Dated | undefined;
  for (const d of settings.history[key] ?? []) {
    if (d.from <= date && (best === undefined || d.from > best.from)) best = d;
  }
  return best?.value ?? '';
}

/** The floor in force on the date (a claim's live due is at least it). */
export function floorOn(date: string | null): string {
  return valueOn('floor', date) || DEFAULT_FLOOR;
}

/** The late percent in force on the date. */
export function latePctOn(date: string | null): string {
  return valueOn('late-pct', date) || DEFAULT_LATE_PCT;
}

/** The sheet's terms in force on the date, in days. */
export function sheetTermsOn(date: string | null): number {
  const v = valueOn('terms', date);
  return v === '' ? DEFAULT_TERMS : Number(v);
}

/** A grade's own terms in force on the date; undefined when it uses the sheet's. */
export function ownTermsOn(grade: Grade, date: string | null): number | undefined {
  const v = valueOn(`terms-${grade}`, date);
  return v === '' ? undefined : Number(v);
}

/** The terms in force for a grade on the date: its own, else the sheet's. */
export function termsOn(grade: Grade, date: string | null): number {
  return ownTermsOn(grade, date) ?? sheetTermsOn(date);
}

/** A grade's grace days in force on the date; undefined when none. A claim whose person's grade on
 *  its date has a grace then is overdue only once its due-by plus the grace is before the sheet's
 *  today, and its late charge's 30-day boundaries count from there. */
export function graceOn(grade: Grade, date: string | null): number | undefined {
  const v = valueOn(`grace-${grade}`, date);
  return v === '' ? undefined : Number(v);
}

/** The clerk limit in force on the date; '' when none. */
export function clerkLimitOn(date: string | null): string {
  return valueOn('clerk-limit', date);
}

/** The rounding mode in force on the date ('half-up' or 'half-even'); '' when none. A claim whose
 *  date has one in force rounds every live figure by it; with none, by the policy date. */
export function roundingOn(date: string | null): string {
  return valueOn('rounding', date);
}

/** The current policy version: how many policy versions have been made (0: none). */
export function policyVersion(): number {
  return settings.policyVersions?.length ?? 0;
}

/** The policy version in force on the date: the number of versions whose from-date is on or before
 *  it (a version with no from-date counts always). */
export function policyVersionOn(date: string): number {
  return (settings.policyVersions ?? []).filter((from) => from === '' || from <= date).length;
}

/** The cap in force on the date; '' when none. */
export function capOn(date: string | null): string {
  return valueOn('cap', date);
}

/** The proof threshold in force on the date; '' when none. A claim whose due is above the threshold
 *  in force on its date cannot be settled or approved while it has no proofs. */
export function proofThresholdOn(date: string | null): string {
  return valueOn('proof-threshold', date);
}

/** A grade's own proof threshold in force on the date; '' when none (it then uses the sheet's). */
export function ownProofThresholdOn(grade: Grade, date: string | null): string {
  return valueOn(`proof-threshold-${grade}`, date);
}

/** A grade's own clerk limit in force on the date; '' when none (it then uses the sheet's). */
export function ownClerkLimitOn(grade: Grade, date: string | null): string {
  return valueOn(`clerk-limit-${grade}`, date);
}

/** The proof threshold in force for a claim of the grade on the date: the grade's own, else the sheet's. */
export function gradeProofThresholdOn(grade: Grade, date: string | null): string {
  return ownProofThresholdOn(grade, date) || proofThresholdOn(date);
}

/** The note threshold in force on the date; '' when none. A claim whose due is above the threshold
 *  in force on its date cannot be opened while its note is empty. */
export function noteThresholdOn(date: string | null): string {
  return valueOn('note-threshold', date);
}

/** The review threshold in force on the date; '' when none. A claim whose due is above the
 *  threshold in force on its date goes to REVIEW when opened, for a steward to review into OPEN. */
export function reviewThresholdOn(date: string | null): string {
  return valueOn('review-threshold', date);
}

/** Re-read the sheet's settings from the store. */
/** One policy version as listed: its number, from-date ('' when none), the key and value its change
 *  set, how many of the sheet's claims have it as their policy version, and the due-total of
 *  those of them that count (two decimals). */
export interface PolicyLine {
  version: number;
  from: string;
  key: string;
  value: string;
  claims: number;
  dueTotal: string;
}

/** The sheet's policy versions, oldest first, as the store holds them now. */
export function loadPolicyLines(sheet: string): Promise<PolicyLine[]> {
  return getJson<PolicyLine[]>(`/api/sheets/${encodeURIComponent(sheet)}/policy`);
}

export async function loadSettings(sheet: string): Promise<void> {
  apply(await getJson<Settings>(`${base(sheet)}/settings`));
}

/** Forget the settings shown (no sheet loaded). */
export function clearSettings(): void {
  apply({ clerkLimit: null, floor: DEFAULT_FLOOR, terms: DEFAULT_TERMS, latePct: DEFAULT_LATE_PCT, roles: [], policyDate: '', periodNumberingFrom: '', gradeTerms: {}, cap: '', history: {}, permissions: noPermissions(), graceDays: '', entryDate: '', pot: '', parent: '', fiscalStartMonth: 1, alertThreshold: '', escalateAfter: '', scoreMid: '', scoreHigh: '', scoreLog: '', maxOpen: '', reviewSla: '', pendingSla: '', proofKinds: '', defaultGrade: '', policyVersions: [] });
}

/** Save the settings given (a key left undefined is left as it is): a blank clerk limit removes
 *  it; the floor must be an amount; the terms a whole number of days. */
export async function saveSettings(sheet: string, changed: { gradeGrace?: Partial<Record<Grade, string>>; clerkLimit?: string; floor?: string; terms?: string; latePct?: string; policyDate?: string; periodNumberingFrom?: string; gradeTerms?: Partial<Record<Grade, string>>; cap?: string; rounding?: string; proofThreshold?: string; gradeProofThreshold?: Partial<Record<Grade, string>>; gradeClerkLimit?: Partial<Record<Grade, string>>; noteThreshold?: string; reviewThreshold?: string; permissions?: Partial<Record<PermissionAction, string>>; graceDays?: string; entryDate?: string; pot?: string; alertThreshold?: string; escalateAfter?: string; scoreMid?: string; scoreHigh?: string; scoreLog?: string; maxOpen?: string; reviewSla?: string; pendingSla?: string; proofKinds?: string; defaultGrade?: string; parent?: string; fiscalStartMonth?: string },
  from: Partial<Record<DatedKey, string>> = {}): Promise<void> {
  const body: { gradeGrace?: Partial<Record<Grade, string>>; clerkLimit?: string; floor?: string; terms?: string; latePct?: string; policyDate?: string; periodNumberingFrom?: string; gradeTerms?: Partial<Record<Grade, string>>; cap?: string; rounding?: string; proofThreshold?: string; gradeProofThreshold?: Partial<Record<Grade, string>>; gradeClerkLimit?: Partial<Record<Grade, string>>; noteThreshold?: string; reviewThreshold?: string; permissions?: Partial<Record<PermissionAction, string>>; graceDays?: string; entryDate?: string; pot?: string; alertThreshold?: string; escalateAfter?: string; scoreMid?: string; scoreHigh?: string; scoreLog?: string; maxOpen?: string; reviewSla?: string; pendingSla?: string; proofKinds?: string; defaultGrade?: string; parent?: string; fiscalStartMonth?: string; from?: Partial<Record<DatedKey, string>> } = {};
  if (changed.clerkLimit !== undefined) {
    const v = changed.clerkLimit.trim();
    if (v && !MONEY.test(v)) throw new Error('Enter the clerk limit as an amount of 0.00 or more, with up to two decimals.');
    body.clerkLimit = v;
  }
  if (changed.floor !== undefined) {
    const v = changed.floor.trim();
    if (!MONEY.test(v)) throw new Error('Enter the floor as an amount of 0.00 or more, with up to two decimals.');
    body.floor = v;
  }
  if (changed.terms !== undefined) {
    const v = changed.terms.trim();
    if (!DAYS.test(v)) throw new Error('Enter the terms as a whole number of days, 0 or more.');
    body.terms = v;
  }
  if (changed.gradeTerms !== undefined) {
    const out: Partial<Record<Grade, string>> = {};
    for (const [grade, raw] of Object.entries(changed.gradeTerms) as [Grade, string | undefined][]) {
      if (raw === undefined) continue;
      const v = raw.trim();
      if (v && !DAYS.test(v)) throw new Error(`Enter the terms for grade ${grade} as a whole number of days, 0 or more (blank: the sheet's terms).`);
      out[grade] = v;
    }
    if (Object.keys(out).length > 0) body.gradeTerms = out;
  }
  if (changed.gradeGrace !== undefined) {
    const out: Partial<Record<Grade, string>> = {};
    for (const [grade, raw] of Object.entries(changed.gradeGrace) as [Grade, string | undefined][]) {
      if (raw === undefined) continue;
      const v = raw.trim();
      if (v && !DAYS.test(v)) throw new Error(`Enter the grace for grade ${grade} as a whole number of days, 0 or more, or leave it blank for none.`);
      out[grade] = v;
    }
    if (Object.keys(out).length > 0) body.gradeGrace = out;
  }
  if (changed.latePct !== undefined) {
    const v = changed.latePct.trim();
    if (!MONEY.test(v)) throw new Error('Enter the late percent as a percent of 0.00 or more, with up to two decimals.');
    body.latePct = v;
  }
  if (changed.policyDate !== undefined) {
    const v = changed.policyDate.trim();
    if (v && !DATE.test(v)) throw new Error("Enter the policy date as YYYY-MM-DD, or leave it blank for the sheet's today.");
    body.policyDate = v;
  }
  if (changed.periodNumberingFrom !== undefined) {
    const v = changed.periodNumberingFrom.trim();
    if (v && !DATE.test(v)) throw new Error('Enter the period numbering from date as YYYY-MM-DD, or leave it blank for off.');
    body.periodNumberingFrom = v;
  }
  if (changed.entryDate !== undefined) {
    const v = changed.entryDate.trim();
    if (v && !DATE.test(v)) throw new Error('Enter the entry date as YYYY-MM-DD, or leave it blank for off.');
    body.entryDate = v;
  }
  if (changed.cap !== undefined) {
    const v = changed.cap.trim();
    if (v && !MONEY.test(v)) throw new Error('Enter the cap as an amount of 0.00 or more, with up to two decimals, or leave it blank for none.');
    body.cap = v;
  }
  if (changed.rounding !== undefined) {
    const v = changed.rounding.trim();
    if (v && v !== 'half-up' && v !== 'half-even') throw new Error('Enter the rounding mode as half-up or half-even, or leave it blank for none.');
    body.rounding = v;
  }
  if (changed.proofThreshold !== undefined) {
    const v = changed.proofThreshold.trim();
    if (v && !MONEY.test(v)) throw new Error('Enter the proof threshold as an amount of 0.00 or more, with up to two decimals, or leave it blank for none.');
    body.proofThreshold = v;
  }
  if (changed.gradeClerkLimit !== undefined) {
    const out: Partial<Record<Grade, string>> = {};
    for (const [grade, raw] of Object.entries(changed.gradeClerkLimit) as [Grade, string | undefined][]) {
      if (raw === undefined) continue;
      const v = raw.trim();
      if (v && !MONEY.test(v)) throw new Error(`Enter the clerk limit for grade ${grade} as an amount of 0.00 or more, with up to two decimals, or leave it blank for the sheet's.`);
      out[grade] = v;
    }
    if (Object.keys(out).length > 0) body.gradeClerkLimit = out;
  }
  if (changed.gradeProofThreshold !== undefined) {
    const out: Partial<Record<Grade, string>> = {};
    for (const [grade, raw] of Object.entries(changed.gradeProofThreshold) as [Grade, string | undefined][]) {
      if (raw === undefined) continue;
      const v = raw.trim();
      if (v && !MONEY.test(v)) throw new Error(`Enter the proof threshold for grade ${grade} as an amount of 0.00 or more, with up to two decimals, or leave it blank for the sheet's.`);
      out[grade] = v;
    }
    if (Object.keys(out).length > 0) body.gradeProofThreshold = out;
  }
  if (changed.noteThreshold !== undefined) {
    const v = changed.noteThreshold.trim();
    if (v && !MONEY.test(v)) throw new Error('Enter the note threshold as an amount of 0.00 or more, with up to two decimals, or leave it blank for none.');
    body.noteThreshold = v;
  }
  if (changed.reviewThreshold !== undefined) {
    const v = changed.reviewThreshold.trim();
    if (v && !MONEY.test(v)) throw new Error('Enter the review threshold as an amount of 0.00 or more, with up to two decimals, or leave it blank for none.');
    body.reviewThreshold = v;
  }
  if (changed.graceDays !== undefined) {
    const v = changed.graceDays.trim();
    if (v && !DAYS.test(v)) throw new Error('Enter the grace days as a whole number of days, 0 or more, or leave it blank for off.');
    body.graceDays = v;
  }
  if (changed.fiscalStartMonth !== undefined) {
    const v = changed.fiscalStartMonth.trim();
    if (!/^\d{1,2}$/.test(v) || Number(v) < 1 || Number(v) > 12) throw new Error('Enter the fiscal year start month as a whole number from 1 to 12.');
    body.fiscalStartMonth = v;
  }
  if (changed.pot !== undefined) {
    const v = changed.pot.trim();
    if (v && !MONEY.test(v)) throw new Error('Enter the pot as an amount of 0.00 or more, with up to two decimals, or leave it blank for none.');
    body.pot = v;
  }
  if (changed.alertThreshold !== undefined) {
    const v = changed.alertThreshold.trim();
    if (v && !MONEY.test(v)) throw new Error('Enter the alert threshold as an amount of 0.00 or more, with up to two decimals, or leave it blank for off.');
    body.alertThreshold = v;
  }
  if (changed.escalateAfter !== undefined) {
    const v = changed.escalateAfter.trim();
    if (v && !DAYS.test(v)) throw new Error('Enter the escalation gap as a whole number of days, 0 or more, or leave it blank for off.');
    body.escalateAfter = v;
  }
  if (changed.scoreMid !== undefined) {
    const v = changed.scoreMid.trim();
    if (v && !WHOLE.test(v)) throw new Error('Enter the mid score threshold as a whole number, or leave it blank for none.');
    body.scoreMid = v;
  }
  if (changed.scoreLog !== undefined) {
    const v = changed.scoreLog.trim();
    if (v && v !== 'on') throw new Error('Enter the score log as on, or leave it blank for off.');
    body.scoreLog = v;
  }
  if (changed.scoreHigh !== undefined) {
    const v = changed.scoreHigh.trim();
    if (v && !WHOLE.test(v)) throw new Error('Enter the high score threshold as a whole number, or leave it blank for none.');
    body.scoreHigh = v;
  }
  if (changed.maxOpen !== undefined) {
    const v = changed.maxOpen.trim();
    if (v && !DAYS.test(v)) throw new Error('Enter the maximum open claims as a whole number, 0 or more, or leave it blank for none.');
    body.maxOpen = v;
  }
  if (changed.reviewSla !== undefined) {
    const v = changed.reviewSla.trim();
    if (v && !DAYS.test(v)) throw new Error('Enter the review SLA as a whole number of days, 0 or more, or leave it blank for none.');
    body.reviewSla = v;
  }
  if (changed.pendingSla !== undefined) {
    const v = changed.pendingSla.trim();
    if (v && !DAYS.test(v)) throw new Error('Enter the pending SLA as a whole number of days, 0 or more, or leave it blank for none.');
    body.pendingSla = v;
  }
  if (changed.proofKinds !== undefined) {
    const v = changed.proofKinds.trim();
    if (v && !v.split(',').every((k) => (PROOF_KINDS as readonly string[]).includes(k.trim()))) {
      throw new Error('Enter the proof kinds as a comma separated list of receipt and photo, or leave it blank for none.');
    }
    body.proofKinds = v;
  }
  if (changed.defaultGrade !== undefined) {
    const v = changed.defaultGrade.trim();
    if (v && !(GRADES as readonly string[]).includes(v)) throw new Error('Enter the default grade as one of the grades, or leave it blank for A.');
    body.defaultGrade = v;
  }
  if (changed.parent !== undefined) {
    const v = changed.parent.trim();
    if (v && v === sheet.trim()) throw new Error('A sheet cannot be its own parent.');
    body.parent = v;
  }
  if (changed.permissions !== undefined) {
    const out: Partial<Record<PermissionAction, string>> = {};
    for (const action of PERMISSION_ACTIONS) {
      const raw = changed.permissions[action];
      if (raw === undefined) continue;
      const v = raw.trim();
      if (v && !v.split(',').every((r) => (ROLES as readonly string[]).includes(r.trim()))) {
        throw new Error(`Enter the roles that may ${action} as a comma separated list of clerk and steward, or leave it blank for the standing rule.`);
      }
      out[action] = v;
    }
    if (Object.keys(out).length > 0) body.permissions = out;
  }
  // The from-date of each dated key saved (blank: the sheet's today).
  const sent: Record<DatedKey, boolean> = {
    'clerk-limit': body.clerkLimit !== undefined, floor: body.floor !== undefined, terms: body.terms !== undefined,
    'terms-A': body.gradeTerms?.A !== undefined, 'terms-B': body.gradeTerms?.B !== undefined, 'terms-C': body.gradeTerms?.C !== undefined,
    'late-pct': body.latePct !== undefined, cap: body.cap !== undefined,
    'proof-threshold': body.proofThreshold !== undefined,
    'note-threshold': body.noteThreshold !== undefined,
    'grace-A': body.gradeGrace?.A !== undefined, 'grace-B': body.gradeGrace?.B !== undefined, 'grace-C': body.gradeGrace?.C !== undefined,
    'proof-threshold-A': body.gradeProofThreshold?.A !== undefined, 'proof-threshold-B': body.gradeProofThreshold?.B !== undefined,
    'proof-threshold-C': body.gradeProofThreshold?.C !== undefined,
    rounding: body.rounding !== undefined,
    'review-threshold': body.reviewThreshold !== undefined,
    'clerk-limit-A': body.gradeClerkLimit?.A !== undefined, 'clerk-limit-B': body.gradeClerkLimit?.B !== undefined,
    'clerk-limit-C': body.gradeClerkLimit?.C !== undefined,
  };
  const froms: Partial<Record<DatedKey, string>> = {};
  for (const key of DATED_KEYS) {
    const f = (from[key] ?? '').trim();
    if (!sent[key] || f === '') continue;
    if (!DATE.test(f)) throw new Error(`Enter the from-date for ${key} as YYYY-MM-DD, or leave it blank for the sheet's today.`);
    froms[key] = f;
  }
  if (Object.keys(froms).length > 0) body.from = froms;
  apply(await postJson<Settings>(`${base(sheet)}/settings`, body));
}

/** Assign a role to a user name. */
export async function setRole(sheet: string, user: string, role: string): Promise<void> {
  const u = user.trim();
  const r = role.trim();
  if (!u) throw new Error('Enter a user name.');
  if (!(ASSIGNABLE_ROLES as readonly string[]).includes(r)) throw new Error('Choose a role: clerk, steward, viewer or restricted.');
  apply(await postJson<Settings>(`${base(sheet)}/roles`, { user: u, role: r }));
}
