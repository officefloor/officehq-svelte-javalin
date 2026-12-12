// The active sheet's settings (the clerk limit, the floor, the terms and each grade's own terms, the late percent, the policy date, the period numbering date the cap and the proof threshold), the permission matrix and the roles it assigns to user names.
// Loaded with the sheet's people (people.svelte.ts).
import { getJson, postJson } from '../api/http';
import { sheetToday } from './session.svelte';

/** A viewer sees every screen and figure and may change nothing. */
export type RoleName = 'clerk' | 'steward' | 'viewer' | 'restricted';

export interface Role {
  user: string;
  role: RoleName;
}

/** A steward's delegation of the steward role to `user`, from `from` to `to` inclusive. */
export interface Delegation {
  id: number;
  user: string;
  from: string;
  to: string;
  by: string;
}

export const ROLES: RoleName[] = ['clerk', 'steward', 'viewer', 'restricted'];

/** The roles a permission entry may list: a viewer takes no action. */
export const ACTING_ROLES: RoleName[] = ['clerk', 'steward'];

/** A dated setting's record: its value ('' when blank), in force from `from` (yyyy-mm-dd). */
export interface Dated {
  from: string;
  value: string;
}

/** A policy version: its number (from 1, in the order made), the policy setting whose change made
 *  it, its from-date (null: none, in force on every date) and the value the change set. */
export interface PolicyVersion {
  number: number;
  key: string;
  from: string | null;
  value: string;
}

/** The policy settings, versioned together: every change to one of them is a new policy version. */
export const POLICY_KEYS = ['rounding', 'floor', 'cap', 'terms', 'late-pct', 'clerk-limit'];

/** What the server sends for a sheet's settings. */
export interface SettingsListing {
  values: Record<string, string>;
  starting: Record<string, string>;
  dated: Record<string, Dated[]>;
  versions: PolicyVersion[];
}

/** `values` holds each undated setting by key ('' when it is blank); `starting` each dated key's
 *  value before its first from-date ('' when none) and `dated` its records. */
export const settings = $state({
  sheet: '',
  values: {} as Record<string, string>,
  starting: {} as Record<string, string>,
  dated: {} as Record<string, Dated[]>,
  versions: [] as PolicyVersion[],
  roles: [] as Role[],
  delegations: [] as Delegation[],
});

/** The settings that carry a figure, and so are dated. */
export const DATED_KEYS = ['clerk-limit', 'floor', 'terms', 'terms-A', 'terms-B', 'terms-C', 'grace-A', 'grace-B', 'grace-C', 'late-pct', 'cap', 'proof-threshold', 'proof-threshold-A', 'proof-threshold-B', 'proof-threshold-C', 'clerk-limit-A', 'clerk-limit-B', 'clerk-limit-C', 'note-threshold', 'review-threshold', 'rounding'];

/** A from-date the server accepts: yyyy-mm-dd, or blank for the sheet's today. */
export const FROM = /^(\d{4}-\d{2}-\d{2})?$/;

/** A setting's value in force on `date` ('' when blank): for a dated key the record with the latest
 *  from-date on or before it, else its starting value. */
export function settingOn(key: string, date: string): string {
  if (!DATED_KEYS.includes(key)) return settings.values[key] ?? '';
  let best: Dated | null = null;
  for (const r of settings.dated[key] ?? []) {
    if (r.from <= date && (best === null || r.from > best.from)) best = r;
  }
  return best !== null ? best.value : (settings.starting[key] ?? '');
}

/** The current policy version: the number of policy versions made (0 before the first). */
export function policyVersion(): number {
  return settings.versions.length;
}

/** The policy version in force on `date`: the number of versions whose from-date is on or before
 *  it (a version with no from-date counts always). */
export function policyVersionOn(date: string): number {
  return settings.versions.filter((v) => v.from === null || v.from <= date).length;
}

/** A setting's value in force on the sheet's today ('' when blank). */
export function settingNow(key: string): string {
  return settingOn(key, sheetToday());
}

/** A clerk limit the server accepts: 0 or more, up to two decimals; blank for no limit. */
export const LIMIT = /^(\d{1,10}(\.\d{1,2})?|\.\d{1,2})?$/;

/** A cap the server accepts: 0 or more, up to two decimals; blank for no cap. */
export const CAP = /^(\d{1,10}(\.\d{1,2})?|\.\d{1,2})?$/;

/** A proof threshold the server accepts: 0 or more, up to two decimals; blank for none. */
export const PROOF_THRESHOLD = /^(\d{1,10}(\.\d{1,2})?|\.\d{1,2})?$/;

/** A grade's own proof threshold the server accepts: 0 or more, up to two decimals; blank for the
 *  sheet's. */
export const GRADE_PROOF_THRESHOLD = /^(\d{1,10}(\.\d{1,2})?|\.\d{1,2})?$/;

/** A note threshold the server accepts: 0 or more, up to two decimals; blank for none. */
export const NOTE_THRESHOLD = /^(\d{1,10}(\.\d{1,2})?|\.\d{1,2})?$/;

/** A review threshold: blank (none) or 0.00 or more, with up to two decimals. */
export const REVIEW_THRESHOLD = /^(\d{1,10}(\.\d{1,2})?|\.\d{1,2})?$/;

/** A floor the server accepts: 0 or more, up to two decimals. */
export const FLOOR = /^(\d{1,10}(\.\d{1,2})?|\.\d{1,2})$/;

/** Terms the server accepts: a whole number of days, 0 or more. */
export const TERMS = /^\d{1,4}$/;

/** A grade's own terms the server accepts: a whole number of days, 0 or more, or blank for the
 *  sheet's terms. */
export const GRADE_TERMS = /^(\d{1,4})?$/;

/** A grade's grace days the server accepts: a whole number of days, 0 or more, or blank for none. */
export const GRADE_GRACE = /^(\d{1,4})?$/;

/** The grace days of `grade` in force on a claim's date `date`; null when there are none. */
export function graceOn(grade: string, date: string): number | null {
  const v = settingOn(`grace-${grade}`, date);
  return v === '' ? null : Number(v);
}

/** A late percent the server accepts: 0 or more, up to two decimals. */
export const LATE_PCT = /^(\d{1,7}(\.\d{1,2})?|\.\d{1,2})$/;

/** The percent of an overdue claim's figure added per full 30 days overdue, in force on a claim's
 *  date `date`. */
export function latePctOn(date: string): string {
  return settingOn('late-pct', date) || '0.00';
}

/** The least a claim's live due can be, in force on a claim's date `date`. */
export function floorOn(date: string): string {
  return settingOn('floor', date) || '0.00';
}

/** A policy date the server accepts: yyyy-mm-dd, or blank for the sheet's today. */
export const POLICY_DATE = /^(\d{4}-\d{2}-\d{2})?$/;

/** The date that splits rounding: a claim dated before it rounds half up, on or after it half to
 *  even. The sheet's today when blank. */
export function policyDate(): string {
  return settings.values['policy-date'] || sheetToday();
}

/** A rounding mode the server accepts: half-up or half-even, or blank for none. */
export const ROUNDING = /^(half-up|half-even)?$/;

/** The rounding mode in force on a claim's date `date`; '' when there is none. */
export function roundingModeOn(date: string): string {
  return settingOn('rounding', date);
}

/** A period numbering date the server accepts: yyyy-mm-dd, or blank for off. */
export const PERIOD_NUMBERING_FROM = /^(\d{4}-\d{2}-\d{2})?$/;

/** An entry date the server accepts: yyyy-mm-dd, or blank for off (new claims default to the
 *  sheet's today). */
export const ENTRY_DATE = /^(\d{4}-\d{2}-\d{2})?$/;

/** A fiscal year start month the server accepts: a month number, 1 to 12. */
export const FISCAL_START_MONTH = /^(0?[1-9]|1[0-2])$/;

/** The month the sheet's fiscal year starts in, 1 to 12 (1 unless set). */
export function fiscalStartMonth(): number {
  return Number(settings.values['fiscal-start-month'] || '1');
}

/** The fiscal year `date` (yyyy-mm-dd) falls in, FY<yyyy>: named by the calendar year its first day falls in. */
export function fiscalYear(date: string): string {
  const year = Number(date.slice(0, 4));
  const month = Number(date.slice(5, 7));
  return `FY${month >= fiscalStartMonth() ? year : year - 1}`;
}

/** Grace days the server accepts: 0 or more whole days, or blank for off. */
export const GRACE_DAYS = /^(\d{1,4})?$/;

/** An escalation gap the server accepts: 0 or more whole days, or blank for off. */
export const ESCALATE_AFTER = /^(\d{1,4})?$/;

/** A review SLA the server accepts: 0 or more whole days, or blank for none. */
export const REVIEW_SLA = /^(\d{1,4})?$/;
export const PENDING_SLA = /^(\d{1,4})?$/;

/** A maximum of open claims per person the server accepts: 0 or more, or blank for none. */
export const MAX_OPEN = /^(\d{1,4})?$/;

/** A score threshold the server accepts: a whole number (may be negative), or blank for none. */
export const SCORE_THRESHOLD = /^(-?\d{1,6})?$/;

/** The actions of the permission matrix: setting `perm-<action>` lists the roles that may take it. */
export const PERM_ACTIONS = ['open', 'settle', 'void', 'reassign', 'close', 'reopen', 'today'];

/** A permission entry the server accepts: roles from clerk and steward, comma separated, or blank
 *  for the standing rule. */
export function validRoles(raw: string): boolean {
  return raw
    .split(',')
    .map((r) => r.trim())
    .every((r) => r === '' || (ACTING_ROLES as string[]).includes(r));
}

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}`;
}

export function fetchSettings(sheet: string): Promise<SettingsListing> {
  return getJson<SettingsListing>(`${base(sheet)}/settings`);
}

export function fetchRoles(sheet: string): Promise<Role[]> {
  return getJson<Role[]>(`${base(sheet)}/roles`);
}

/** Saves a setting; a dated one from `from` (blank: the sheet's today), replacing the value
 *  recorded for that from-date. */
export async function saveSetting(key: string, value: string, from = ''): Promise<void> {
  const sheet = settings.sheet;
  const saved = await postJson<{ key: string; value: string; from: string | null }>(`${base(sheet)}/settings`, {
    key,
    value,
    from,
  });
  if (settings.sheet !== sheet) return;
  if (saved.from === null) {
    settings.values[saved.key] = saved.value;
    return;
  }
  if (POLICY_KEYS.includes(saved.key)) {
    settings.versions.push({ number: settings.versions.length + 1, key: saved.key, from: saved.from, value: saved.value });
  }
  const list = settings.dated[saved.key] ?? (settings.dated[saved.key] = []);
  const i = list.findIndex((r) => r.from === saved.from);
  if (i >= 0) list[i] = { from: saved.from, value: saved.value };
  else list.push({ from: saved.from, value: saved.value });
}

export async function setRole(user: string, role: string): Promise<void> {
  const sheet = settings.sheet;
  const saved = await postJson<Role>(`${base(sheet)}/roles`, { user, role });
  if (settings.sheet !== sheet) return;
  const i = settings.roles.findIndex((r) => r.user === saved.user);
  if (i >= 0) settings.roles[i] = saved;
  else settings.roles.push(saved);
}

/** The role `user` has on the active sheet on the date its figures are worked out for (the as-of
 *  date while one is set, with the roles and delegations the sheet had then): steward while a
 *  delegation of the steward role covers that date, else as assigned (clerk unless one was). */
export function roleOf(user: string): RoleName {
  const assigned = settings.roles.find((r) => r.user === user)?.role ?? 'clerk';
  if (assigned === 'steward') return assigned;
  const day = sheetToday();
  return settings.delegations.some((d) => d.user === user && d.from <= day && d.to >= day) ? 'steward' : assigned;
}

export function fetchDelegations(sheet: string): Promise<Delegation[]> {
  return getJson<Delegation[]>(`${base(sheet)}/delegations`);
}

/** Delegates the steward role to `user` from `from` to `to` (blank from: the sheet's today; blank
 *  to: the from-date). Rejects when the server refuses it. */
export async function delegate(user: string, from: string, to: string): Promise<void> {
  const sheet = settings.sheet;
  const saved = await postJson<Delegation>(`${base(sheet)}/delegations`, { user, from, to });
  if (settings.sheet !== sheet) return;
  settings.delegations.push(saved);
}

/** Proof kinds the server accepts: a comma separated list of receipt and photo; blank for none. */
export const PROOF_KINDS_LIST = /^(\s*(receipt|photo)\s*(,\s*(receipt|photo)\s*)*)?$/;

/** A pot the server accepts: 0 or more, up to two decimals; blank for none. */
export const POT = /^(\d{1,10}(\.\d{1,2})?|\.\d{1,2})?$/;

/** An alert threshold the server accepts: 0 or more, up to two decimals; blank for off. */
export const ALERT_THRESHOLD = /^(\d{1,10}(\.\d{1,2})?|\.\d{1,2})?$/;
