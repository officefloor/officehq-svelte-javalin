// The active sheet's settings, by key; a value is null when blank. Re-read from the store whenever a
// sheet is loaded. clerk-limit: the highest due a clerk may settle, two decimals; blank is no limit.
// floor: the least a claim's live due can be, two decimals; it starts at 1.00 and cannot be blank.
// terms: the business days (not Saturday, Sunday or a holiday) after a claim's date it is due by, a whole number; it starts at 14 and cannot be blank.
// terms-A, terms-B, terms-C: a grade's own terms, a whole number, or blank for the sheet's terms. A claim's
// due-by is fixed by the server when the claim is created, from the person's own terms, else their grade's, else the sheet's.
// late-pct: the percent of its figure (plus the charges already gained, compounding) an overdue claim gains for every full 30 days it is overdue, two
// decimals; it starts at 0.00 and cannot be blank.
// policy-date: yyyy-mm-dd, or blank for the sheet's today. A claim dated before it rounds half up, one
// dated on or after it half to even; a correction rounds by the date of the claim it corrects.
// period-numbering-from: yyyy-mm-dd, or blank for off. While it is a date and the sheet's today is on or
// after it, a claim opened is numbered within its period (<period name>-<n>, or X-<n> in no period).
// entry-date: yyyy-mm-dd, or blank for off. While it is set, a new claim with a blank date takes it in
// place of the sheet's today (the claim form, the quick-add bar, a pasted line, a correction). Not dated.
// grace-days: a whole number, or blank for off. When the sheet's today is changed, the server closes every
// open period whose to-date plus the grace days is before the new today. Not dated.
// escalate-after: a whole number of days, or blank for off. Not dated. Reminding a claim whose previous
// reminder was at least that many days before the sheet's today escalates it (ESCALATE), once per claim ever.
// pending-sla: likewise for a PENDING claim and its pending day (the sheet's today when it last went to
// PENDING): one past it is pending-late. Not dated.
// review-sla: a whole number of days, or blank for none. Not dated. A REVIEW claim whose review day (the
// sheet's today when it went to REVIEW) plus the SLA is before the sheet's today is review-late.
// max-open: a whole number 0 or more, or blank for none. Not dated. The server refuses opening a claim
// (alone, by the bulk button or a paste) of a person who already has that many OPEN or PENDING claims.
// score-mid, score-high: whole numbers (they may be negative), or blank for none. Not dated. While both are
// set, each person shows a band by their score (see scoreBand).
// score-log: on, or blank for off. Not dated. While it is on, changing the sheet's today writes a SCORE audit
// line per person (the server does it).
// grace-A, grace-B, grace-C: a grade's grace days, a whole number, or blank for none (dated). A claim whose
// person's grade in force on its date has a grace in force on that date is overdue only when its due-by plus
// the grace is before the sheet's today, and its late charge's 30-day boundaries count from there.
// cap: the most a person's due-total plus their cut total can be, two decimals; blank means no cap.
// proof-threshold: two decimals; blank means none. A claim whose due is above the threshold in force on its
// date cannot be settled or approved while its proofs count is 0 (the server refuses it).
// proof-threshold-A, proof-threshold-B, proof-threshold-C: a grade's own proof threshold, two decimals, or blank
// for none (dated). For a claim, the threshold in force is its person's grade's in force on the claim's date when
// one is set, else the sheet's.
// clerk-limit-A, clerk-limit-B, clerk-limit-C: a grade's own clerk limit, two decimals, or blank for none
// (dated). For a claim, the limit in force is its person's grade's on the sheet's today when one is set,
// else the sheet's (the server decides).
// note-threshold: two decimals; blank means none. A claim whose due is above the threshold in force on its
// date cannot be opened while its note is empty (the server refuses it).
// review-threshold: two decimals; blank means none (dated). A claim whose due is above the threshold in force on
// its date goes to REVIEW when opened, until a steward reviews it (the server decides).
// fiscal-start-month: the month (1 to 12) a fiscal year starts in; it is 1 unless set and cannot be blank. Not dated.
// A fiscal year is named FY<yyyy> by the calendar year of its first day (see fiscalYearOf).
// pot: two decimals; blank means none. Not dated. Each member of a balanced pool is shown a cut of it
// (see pools.svelte.ts).
// alert-threshold: two decimals; blank means off. Not dated. After a change, the server writes an ALERT
// for each person whose due-total crosses above it.
// proof-kinds: a comma separated list of receipt and photo; blank means none. Not dated. While set, a claim
// whose due is above the proof threshold needs a proof of each listed kind to be settled or approved (the server refuses it).
// default-grade: one of the sheet's grades (A, B, C or one added); blank means A. Not dated. The quick-add bar gives a new person
// it, and an import line with a blank grade uses it (the server decides); changing it changes no one.
// parent: the id of a parent sheet, or blank for none. Not dated. A grade with no rate in force on a date
// takes the parent's (up to three levels up; see rates.svelte.ts). The server refuses the sheet itself, a
// sheet never loaded, and a sheet that has this sheet as an ancestor.
// rounding: half-up or half-even; blank means none. Dated. A claim whose round date has a mode in force
// rounds every live figure by it; with none in force it rounds by the policy date (see roundsHalfUp).
// The settings that carry a figure (DATED_KEYS) are dated: each save records its value from a from-date
// (blank: the sheet's today), keeping the others. The value in force on a date is the one with the latest
// from-date on or before it, and before every from-date the key's starting value (floor 1.00, late-pct
// 0.00, terms 14; the others none). A claim's floor is the one in force on its date (its late percent, that on each 30-day boundary); the
// clerk limit the one in force on its date; a person's cap the one in force on the date of their latest
// claim that counts. policy-date and period-numbering-from are
// not dated.
import { getJson, putJson } from './api/http';
import { shownToday } from './session.svelte';
import { loadInherited } from './rates.svelte';
import { sheetGrades } from './grades.svelte';

export const SETTING_KEYS = ['clerk-limit', 'floor', 'terms', 'terms-A', 'terms-B', 'terms-C', 'grace-A', 'grace-B', 'grace-C', 'late-pct', 'policy-date', 'rounding',
  'period-numbering-from', 'entry-date', 'grace-days', 'escalate-after', 'review-sla', 'pending-sla', 'max-open', 'score-mid', 'score-high', 'score-log', 'fiscal-start-month', 'cap', 'proof-threshold', 'proof-threshold-A', 'proof-threshold-B', 'proof-threshold-C', 'clerk-limit-A', 'clerk-limit-B', 'clerk-limit-C', 'note-threshold', 'review-threshold', 'pot', 'alert-threshold', 'proof-kinds', 'default-grade', 'parent', 'perm-open', 'perm-settle', 'perm-void', 'perm-reassign', 'perm-close',
  'perm-reopen', 'perm-today'] as const;
/** The permission matrix: for each action, the roles that may take it (comma separated); blank keeps the
 *  standing rule (open, settle, void and close by clerk and steward; reassign and reopen by steward; today by anyone but a viewer).
 *  The server enforces it. Not dated. */
/** The kinds a proof may be; a proof added with none chosen is a receipt. */
export const PROOF_KINDS = ['receipt', 'photo'] as const;
export type ProofKind = (typeof PROOF_KINDS)[number];

export const PERM_KEYS = ['perm-open', 'perm-settle', 'perm-void', 'perm-reassign', 'perm-close', 'perm-reopen', 'perm-today'] as const;
export type PermKey = (typeof PERM_KEYS)[number];
function isPerm(key: SettingKey): boolean {
  return (PERM_KEYS as readonly string[]).includes(key);
}
/** The standing rule each action keeps while its entry is blank. */
export const STANDING_PERMS: Record<PermKey, string> = {
  'perm-open': 'clerk,steward', 'perm-settle': 'clerk,steward', 'perm-void': 'clerk,steward',
  'perm-reassign': 'steward', 'perm-close': 'clerk,steward', 'perm-reopen': 'steward', 'perm-today': 'clerk,steward',
};
/** The per-grade terms keys. */
export const GRADE_TERMS_KEYS = ['terms-A', 'terms-B', 'terms-C'] as const;
function isGradeTerms(key: SettingKey): boolean {
  return (GRADE_TERMS_KEYS as readonly string[]).includes(key);
}
/** The per-grade grace keys (dated): a grade's grace days past a claim's due-by, or blank for none. */
export const GRADE_GRACE_KEYS = ['grace-A', 'grace-B', 'grace-C'] as const;
function isGradeGrace(key: SettingKey): boolean {
  return (GRADE_GRACE_KEYS as readonly string[]).includes(key);
}
/** The per-grade proof threshold keys (dated): a grade's own proof threshold, or blank for the sheet's. */
export const GRADE_PROOF_THRESHOLD_KEYS = ['proof-threshold-A', 'proof-threshold-B', 'proof-threshold-C'] as const;
function isGradeProofThreshold(key: SettingKey): boolean {
  return (GRADE_PROOF_THRESHOLD_KEYS as readonly string[]).includes(key);
}
/** The per-grade clerk limit keys (dated): a grade's own clerk limit, or blank for the sheet's. */
export const GRADE_CLERK_LIMIT_KEYS = ['clerk-limit-A', 'clerk-limit-B', 'clerk-limit-C'] as const;
function isGradeClerkLimit(key: SettingKey): boolean {
  return (GRADE_CLERK_LIMIT_KEYS as readonly string[]).includes(key);
}
export type SettingKey = (typeof SETTING_KEYS)[number];
/** The dated keys: each value is recorded from a from-date. */
export const DATED_KEYS = ['clerk-limit', 'floor', 'terms', 'terms-A', 'terms-B', 'terms-C', 'late-pct', 'cap', 'proof-threshold', 'note-threshold', 'review-threshold', 'grace-A', 'grace-B', 'grace-C',
  'proof-threshold-A', 'proof-threshold-B', 'proof-threshold-C', 'rounding', 'clerk-limit-A', 'clerk-limit-B', 'clerk-limit-C'] as const;
export type DatedKey = (typeof DATED_KEYS)[number];
export function isDated(key: SettingKey): key is DatedKey {
  return (DATED_KEYS as readonly string[]).includes(key);
}
type DatedValue = { from: string; value: string | null };

/** The policy settings, versioned together: every save of one of them is a new policy version. */
export const POLICY_KEYS = ['rounding', 'floor', 'cap', 'terms', 'late-pct', 'clerk-limit'] as const;
/** A policy version: its number (from 1, in the order made), the key whose change made it, and its
 *  from-date (null: it counts always). */
export type PolicyVersion = { version: number; key: string; from: string | null };

/** A line of the policy viewer: a version, its from-date (null: from the start), its key and the value
 *  it set (null: blank), and how many claims it is the policy version of. */
export type PolicyLine = { version: number; from: string | null; key: string; value: string | null; claims: number };

/** The sheet's policy versions, oldest first, as the store holds them now. */
export async function loadPolicyLines(sheet: string): Promise<PolicyLine[]> {
  return getJson<PolicyLine[]>(`/api/sheets/${encodeURIComponent(sheet)}/policy`);
}

/** values: the undated keys' values; dated: each dated key's recorded values, oldest from-date first. */
export const settings = $state<{
  sheet: string | null;
  values: Partial<Record<SettingKey, string | null>>;
  dated: Partial<Record<DatedKey, DatedValue[]>>;
  versions: PolicyVersion[];
}>({
  sheet: null,
  values: {},
  dated: {},
  versions: [],
});

/** The current policy version number: how many policy versions there are (0 with none). */
export function policyVersion(): number {
  return settings.versions.length;
}

/** The policy version in force on a date: the number of versions whose from-date is on or before
 *  it (a version with no from-date counts always). */
export function policyVersionOn(date: string): number {
  return settings.versions.filter((v) => v.from === null || v.from <= date).length;
}

/** The starting value of a dated key, in force before every from-date; null for a key with none. */
const STARTING: Record<DatedKey, string | null> = {
  'clerk-limit': null, floor: '1.00', terms: '14', 'terms-A': null, 'terms-B': null, 'terms-C': null, 'grace-A': null, 'grace-B': null, 'grace-C': null, 'late-pct': '0.00', cap: null,
  'proof-threshold': null, 'proof-threshold-A': null, 'proof-threshold-B': null, 'proof-threshold-C': null, 'note-threshold': null, 'review-threshold': null, rounding: null,
  'clerk-limit-A': null, 'clerk-limit-B': null, 'clerk-limit-C': null,
};

/** A dated key's value in force on a date: the latest from-date on or before it, else its starting value. */
export function valueOn(key: DatedKey, date: string | null): string | null {
  let found: DatedValue | null = null;
  if (date !== null) {
    for (const d of settings.dated[key] ?? []) {
      if (d.from <= date && (found === null || d.from > found.from)) found = d;
    }
  }
  return found === null ? (STARTING[key] ?? null) : found.value;
}

/** A setting's value as it stands on the sheet's today (null when blank, or a dated key with none). */
export function current(key: SettingKey): string | null {
  return isDated(key) ? valueOn(key, shownToday()) : (settings.values[key] ?? null);
}

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/settings`;
}

/** The floor every sheet starts with. */
export const DEFAULT_FLOOR = '1.00';

/** The floor in force on a claim's date, in cents. */
export function floorCents(date: string): number {
  const [whole, frac = ''] = (valueOn('floor', date) ?? DEFAULT_FLOOR).split('.');
  return Number(whole) * 100 + Number(frac.padEnd(2, '0'));
}

/** The cap in force on a date (the sheet's today when null) in cents; null when there is none. */
export function capCents(date: string | null = null): number | null {
  const v = valueOn('cap', date ?? shownToday());
  if (v === null || v === undefined) return null;
  const [whole, frac = ''] = v.split('.');
  return Number(whole) * 100 + Number(frac.padEnd(2, '0'));
}

/** The terms every sheet starts with. */
export const DEFAULT_TERMS = '14';


/** The late percent every sheet starts with. */
export const DEFAULT_LATE_PCT = '0.00';

/** The late percent in force on a date (a late-charge boundary), in hundredths of a percent. */
export function latePctHundredths(date: string): number {
  const [whole, frac = ''] = (valueOn('late-pct', date) ?? DEFAULT_LATE_PCT).split('.');
  return Number(whole) * 100 + Number(frac.padEnd(2, '0'));
}

/** The sheet's policy date (yyyy-mm-dd): the policy-date setting, or the sheet's today when blank. */
export function policyDate(): string | null {
  return settings.values['policy-date'] ?? shownToday();
}

/** The rounding modes a sheet's rounding setting may be (blank: none, the policy date decides). */
export const ROUNDING_MODES = ['half-up', 'half-even'] as const;

/** Whether a claim rounding by this date rounds half up: by the rounding mode in force on that date
 *  when one is; otherwise when dated before the policy date (on or after it, half to even). */
export function roundsHalfUp(roundDate: string): boolean {
  const mode = valueOn('rounding', roundDate);
  if (mode === 'half-up') return true;
  if (mode === 'half-even') return false;
  const policy = policyDate();
  return policy !== null && roundDate < policy;
}

/** A date as entered: yyyy-mm-dd and a real day. */
function validDate(t: string): boolean {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(t)) return false;
  const d = new Date(`${t}T00:00:00Z`);
  return !Number.isNaN(d.getTime()) && d.toISOString().slice(0, 10) === t;
}

/** A setting's value as entered: an amount 0.00 or more with up to two decimals; clerk-limit may also be blank. */
export function validSetting(key: SettingKey, text: string): boolean {
  const t = text.trim();
  if (isPerm(key)) return t === '' || t.split(',').every((r) => ['clerk', 'steward'].includes(r.trim()));
  if (key === 'parent') return true;
  if (key === 'score-log') return t === '' || t === 'on';
  if (key === 'default-grade') return t === '' || sheetGrades().includes(t);
  if (key === 'proof-kinds') return t === '' || t.split(',').every((k) => (PROOF_KINDS as readonly string[]).includes(k.trim()));
  if (key === 'rounding') return t === '' || (ROUNDING_MODES as readonly string[]).includes(t);
  if (key === 'fiscal-start-month') return /^\d{1,2}$/.test(t) && Number(t) >= 1 && Number(t) <= 12;
  if (t === '') return key === 'clerk-limit' || key === 'cap' || key === 'proof-threshold' || key === 'note-threshold' || key === 'review-threshold' || key === 'pot' || key === 'alert-threshold' || key === 'policy-date' || key === 'period-numbering-from' || key === 'entry-date' || key === 'grace-days' || key === 'escalate-after' || key === 'review-sla' || key === 'pending-sla' || key === 'max-open' || key === 'score-mid' || key === 'score-high' || isGradeTerms(key) || isGradeGrace(key) || isGradeProofThreshold(key) || isGradeClerkLimit(key);
  if (key === 'policy-date' || key === 'period-numbering-from' || key === 'entry-date') return validDate(t);
  if (key === 'score-mid' || key === 'score-high') return /^-?\d{1,9}$/.test(t);
  if (key === 'terms' || key === 'grace-days' || key === 'escalate-after' || key === 'review-sla' || key === 'pending-sla' || key === 'max-open' || isGradeTerms(key) || isGradeGrace(key)) return /^\d{1,5}$/.test(t);
  return /^\d{1,10}(\.\d{1,2})?$/.test(t);
}

type Loaded = { values: Partial<Record<SettingKey, string | null>>; dated: Partial<Record<DatedKey, DatedValue[]>>; versions: PolicyVersion[] };

export async function loadSettings(sheet: string): Promise<void> {
  settings.sheet = sheet;
  settings.values = {};
  settings.dated = {};
  settings.versions = [];
  const s = await getJson<Loaded>(base(sheet));
  if (settings.sheet === sheet) {
    settings.values = s.values;
    settings.dated = s.dated;
    settings.versions = s.versions ?? [];
  }
}

/** Sets a setting (blank clears it); a dated one from a from-date (blank: the sheet's today),
 *  replacing the value recorded with that from-date. */
export async function saveSetting(sheet: string, key: SettingKey, value: string, from: string): Promise<void> {
  const s = await putJson<{ key: SettingKey; value: string | null; from: string | null }>(base(sheet), { key, value, from });
  if (settings.sheet !== sheet) return;
  if (isDated(s.key) && s.from !== null) {
    const list = (settings.dated[s.key] ?? []).filter((d) => d.from !== s.from);
    list.push({ from: s.from, value: s.value });
    list.sort((a, b) => (a.from < b.from ? -1 : a.from > b.from ? 1 : 0));
    settings.dated[s.key] = list;
  } else {
    settings.values[s.key] = s.value;
  }
  if (s.key === 'parent') await loadInherited(sheet);
  if ((POLICY_KEYS as readonly string[]).includes(s.key)) {
    // a new policy version: re-read them, as another user may have made one meanwhile
    const fresh = await getJson<Loaded>(base(sheet));
    if (settings.sheet === sheet) settings.versions = fresh.versions ?? [];
  }
}

/** A from-date as entered: blank (the sheet's today) or yyyy-mm-dd and a real day. */
export function validFrom(text: string): boolean {
  const t = text.trim();
  return t === '' || validDate(t);
}

/** The grace days of a grade in force on a date; 0 with none. */
export function graceDays(grade: string | null, date: string): number {
  if (grade === null) return 0;
  const v = valueOn(`grace-${grade}` as DatedKey, date);
  return v === null ? 0 : Number(v);
}

/** The sheet's pending SLA in days; null with none. */
export function pendingSla(): number | null {
  const v = current('pending-sla');
  return v === null || v === '' ? null : Number(v);
}

/** The sheet's review SLA in days; null with none. */
export function reviewSla(): number | null {
  const v = current('review-sla');
  return v === null || v === '' ? null : Number(v);
}

/** A person's band for a score: HIGH at or above score-high, MID at or above score-mid, else LOW;
 *  null while either threshold is blank. */
export function scoreBand(score: number): 'HIGH' | 'MID' | 'LOW' | null {
  const mid = current('score-mid');
  const high = current('score-high');
  if (mid === null || mid === '' || high === null || high === '') return null;
  if (score >= Number(high)) return 'HIGH';
  if (score >= Number(mid)) return 'MID';
  return 'LOW';
}

/** The month a fiscal year starts in, 1 to 12; 1 unless set. */
export const DEFAULT_FISCAL_START_MONTH = '1';

/** The name (FY<yyyy>, by the calendar year of its first day) of the fiscal year a date (yyyy-mm-dd) falls in. */
export function fiscalYearOf(date: string): string {
  const start = Number(settings.values['fiscal-start-month'] ?? DEFAULT_FISCAL_START_MONTH);
  const year = Number(date.slice(0, 4));
  const month = Number(date.slice(5, 7));
  return `FY${month >= start ? year : year - 1}`;
}
