// The rates of each grade on the active sheet, and the dues they give. Shared reactive state.
import { getJson, postJson } from './api/http';
import { session, figureDay } from './session.svelte';
import { gradeOn, gradeOf, people, liveClaims, type Grade, type Person } from './people.svelte';
import { claims, counts, isCorrection, isDeferred, type Claim } from './claims.svelte';
import { settings, floorOn, latePctOn, graceOn, roundingOn, capOn } from './settings.svelte';
import { personCutCents } from './pools.svelte';

/** A grade's rate: `pct` is a percent with two decimals, in force from `from` (yyyy-mm-dd), or
 *  from the beginning of time when `from` is null, through `to` (inclusive), or with no end when
 *  `to` is null. A sheet's own rate carries `version`: how many versions its grade and from-date
 *  have (the newest, in force, is the one shown). */
export type Rate = { grade: Grade; pct: string; from: string | null; to: string | null; version?: number;
  /** Null when the newest version applies to every claim; for a forward-only one (saved with a
   *  from-date on or after the sheet's today), only claims with a greater id (added after it was
   *  saved) use it. */
  after?: number | null;
  /** The replaced versions, newest first: a claim a forward-only version is not for uses the newest
   *  of these it may use. */
  older?: RateVersion[] };

/** A replaced version of a rate, with its forward-only mark (see Rate.after). */
export type RateVersion = { pct: string; to: string | null; after: number | null };

/** `list` is the sheet's own rates; `inherited` its ancestors' rates, nearest first (the parent's,
 *  then the parent's parent's, up to three levels up; then, for a cloned sheet, the sheet it was cloned from and its own). */
export const rates = $state({ sheet: '', list: [] as Rate[], inherited: [] as Rate[][] });

/** A rate as entered: a percent, 0.00 or more, with up to two decimals. */
export const PCT = /^\d{1,8}(\.\d{1,2})?$/;

/** Shown for a due or rate that cannot be worked out (no rate of the grade applies). */
export const NA = 'n/a';

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/rates`;
}

/** Re-read the rates of `sheet` from the store. A reply for a sheet no longer active is dropped. */
export async function loadRates(sheet: string): Promise<void> {
  if (rates.sheet !== sheet) {
    rates.sheet = sheet;
    rates.list = [];
    rates.inherited = [];
  }
  if (!sheet) return;
  const [list, inherited] = await Promise.all([getJson<Rate[]>(base(sheet)), getJson<Rate[][]>(`${base(sheet)}/inherited`)]);
  if (session.sheet === sheet) {
    rates.list = list;
    rates.inherited = inherited;
  }
}

/** Re-read the ancestors' rates of `sheet` (after its parent changed). */
export async function loadInheritedRates(sheet: string): Promise<void> {
  if (!sheet) return;
  const inherited = await getJson<Rate[][]>(`${base(sheet)}/inherited`);
  if (session.sheet === sheet) rates.inherited = inherited;
}

/** Sets the rate of `grade` from `from` (blank: from the beginning of time) through `to` (blank: no
 *  end), as a new version of that grade and from-date (the one it replaces is kept as an older
 *  version). */
export async function setRate(grade: Grade, pct: string, from: string, to: string): Promise<Rate> {
  const sheet = session.sheet;
  const r = await postJson<Rate>(base(sheet), { grade, pct, from, to }, session.user);
  if (session.sheet === sheet) {
    rates.list = [...rates.list.filter((x) => !(x.grade === r.grade && x.from === r.from)), r];
  }
  return r;
}

/** Withdraws the newest version of `grade` from `from` (null: from the beginning of time): the
 *  version before it applies again, or with none the rate is gone; then re-reads the sheet's rates. */
export async function withdrawRate(grade: Grade, from: string | null): Promise<void> {
  const sheet = session.sheet;
  await postJson<unknown>(`${base(sheet)}/withdraw`, { grade, from: from ?? '' }, session.user);
  await loadRates(sheet);
}

/** Sets every line of `text` (grade,rate,from,to; the dates may be absent or blank) in order, as
 *  the rate form would, or none when any line breaks its rules; then re-reads the sheet's rates.
 *  Answers how many were set. */
export async function importRates(text: string): Promise<number> {
  const sheet = session.sheet;
  const r = await postJson<{ set: number }>(`${base(sheet)}/import`, { text }, session.user);
  await loadRates(sheet);
  return r.set;
}

/** The rates of `grade`, earliest from-date first (one with none first of all). */
export function ratesOf(grade: Grade): Rate[] {
  return rates.list
    .filter((r) => r.grade === grade)
    .sort((a, b) => (a.from ?? '').localeCompare(b.from ?? ''));
}

/** The rate of `grade` in force on `date` (yyyy-mm-dd): the one with the latest from-date on or
 *  before it, or undefined when none applies — also when that rate's to-date is before the date.
 *  Given `claim` (a claim's id), the rate that claim uses: a forward-only version only counts for a
 *  claim added after it was saved (see seenBy); without one, the rate in force regardless. */
export function rateOn(grade: Grade | undefined, date: string, claim?: number): string | undefined {
  if (grade === undefined) return undefined;
  // None in force on this sheet: the parent's, then the parent's parent's, up to three levels up, then the clone source and its own.
  for (const list of [rates.list, ...rates.inherited]) {
    const pct = inForce(list, grade, date, claim);
    if (pct !== undefined) return pct;
  }
  return undefined;
}

/** The version of `r` that `claim` uses: the newest one applying to every claim or saved before the
 *  claim was added; undefined when there is none. Without a claim, the newest. */
function seenBy(r: Rate, claim?: number): { pct: string; to: string | null } | undefined {
  if (claim === undefined || r.after == null || claim > r.after) return r;
  return (r.older ?? []).find((v) => v.after === null || claim > v.after);
}

/** The rate of `grade` in force on `date` among `list` (as `claim` may use them), or undefined when none applies. */
function inForce(list: Rate[], grade: Grade, date: string, claim?: number): string | undefined {
  let found: { pct: string; to: string | null } | undefined;
  for (const r of list.filter((x) => x.grade === grade).sort((a, b) => (a.from ?? '').localeCompare(b.from ?? ''))) {
    if (r.from !== null && r.from > date) continue;
    const seen = seenBy(r, claim);
    if (seen !== undefined) found = seen;
  }
  if (found?.to != null && found.to < date) return undefined;
  return found?.pct;
}

/** The rate of `grade` in force on the sheet's today, or undefined when none applies. */
export function rateOf(grade: Grade | undefined): string | undefined {
  return rateOn(grade, figureDay());
}

/** A two-decimal value (possibly negative) as a whole number of hundredths. */
export function hundredths(value: string): bigint {
  const neg = value.startsWith('-');
  const [whole, frac = ''] = (neg ? value.slice(1) : value).split('.');
  const n = BigInt(whole) * 100n + BigInt((frac + '00').slice(0, 2));
  return neg ? -n : n;
}

/** A whole number of hundredths shown with two decimals. */
export function showHundredths(n: bigint): string {
  const sign = n < 0n ? '-' : '';
  const a = n < 0n ? -n : n;
  return `${sign}${a / 100n}.${(a % 100n).toString().padStart(2, '0')}`;
}

/** amount × pct / 100 in cents, rounded half to even (or half up, away from zero, when `halfUp`);
 *  null when there is no rate. */
export function dueCents(amount: string, pct: string | undefined, halfUp = false): bigint | null {
  if (pct === undefined) return null;
  const x = hundredths(amount) * hundredths(pct); // cents × 10000
  const neg = x < 0n;
  const a = neg ? -x : x;
  let r = a / 10000n;
  const rest = a % 10000n;
  if (rest > 5000n || (rest === 5000n && (halfUp || r % 2n === 1n))) r += 1n;
  return neg ? -r : r;
}

/** The date a claim rounds by: for a correction, the date of the claim (of the same person) it
 *  corrects; otherwise its own. */
function roundDate(c: Claim): string {
  if (c.corrects === null) return c.date;
  const corrected = claims.list.find((x) => x.personId === c.personId && x.number === c.corrects);
  return corrected?.date ?? c.date;
}

/** Whether a claim's live figures round half up: as the sheet's rounding mode in force on the date it
 *  rounds by says; with none in force, when that date is before the sheet's policy date (the sheet's
 *  today when blank); otherwise they round half to even. */
function roundsHalfUp(c: Claim): boolean {
  const mode = roundingOn(roundDate(c));
  if (mode !== '') return mode === 'half-up';
  return roundDate(c) < (settings.policyDate || figureDay());
}

/** A claim's figure: the due fixed when it was settled, otherwise the due (late charge and floor
 *  included) its person's last statement bound it to, otherwise worked out from the rate of the grade the person had on the
 *  claim's date, in force on that date, rounded as the policy date says (a due that is n/a stays n/a).
 *  It is not floored: the floor is applied to it first, before the late charge (see claimDueCents). */
function figureCents(c: Claim, person: Person, override?: RateOverride): bigint | null {
  if (c.due !== null) return hundredths(c.due);
  if (c.stated) return c.statedDue === null ? null : hundredths(c.statedDue);
  const grade = gradeOn(person, c.date);
  const pct = override !== undefined && grade === override.grade ? override.pct : rateOn(grade, c.date, c.id);
  return dueCents(c.amount, pct, roundsHalfUp(c));
}

/** A candidate rate standing for a grade's rates on every date (see previewRate). */
type RateOverride = { grade: Grade; pct: string };

/** Whole days from `from` to `to` (both yyyy-mm-dd). */
function daysBetween(from: string, to: string): number {
  return Math.round((Date.parse(`${to}T00:00:00Z`) - Date.parse(`${from}T00:00:00Z`)) / 86_400_000);
}

/** `date` (yyyy-mm-dd) plus `days` whole days. */
function addDays(date: string, days: number): string {
  return new Date(Date.parse(`${date}T00:00:00Z`) + days * 86_400_000).toISOString().slice(0, 10);
}

/** Whether a REVIEW claim is late for review: the sheet has a review SLA and the claim's review day
 *  (the sheet's today it went to REVIEW) plus the SLA days is before the sheet's today. */
export function isReviewLate(c: Claim): boolean {
  if (c.status !== 'REVIEW' || settings.reviewSla === '' || !c.reviewOn) return false;
  return addDays(c.reviewOn, Number(settings.reviewSla)) < figureDay();
}

/** Whether a PENDING claim is late: the sheet has a pending SLA and the claim's pending day
 *  (the sheet's today it last went to PENDING) plus the SLA days is before the sheet's today. */
export function isPendingLate(c: Claim): boolean {
  if (c.status !== 'PENDING' || settings.pendingSla === '' || !c.pendingOn) return false;
  return addDays(c.pendingOn, Number(settings.pendingSla)) < figureDay();
}

/** A claim's late charge in cents: for each full 30 days an overdue claim is overdue, the sheet's late
 *  percent in force on that boundary date (its due-by plus its grace, see lateFrom, plus 30, 60, 90 ... days) of its figure plus the charges of the boundaries before it (compounding), each rounded
 *  as the policy date says, added up; a boundary whose percent is 0.00 adds nothing. It follows the
 *  sheet's today until a statement binds it (with the figure) or settling freezes it into the due. A correction
 *  gains none, and so does a claim whose late charge was waived. */
function lateCents(c: Claim, person: Person, figure: bigint): bigint {
  if (c.waived || !isOverdue(c, person) || figure <= 0n) return 0n;
  const from = lateFrom(c, person);
  const periods = Math.floor(daysBetween(from, figureDay()) / 30);
  let cents = 0n;
  for (let k = 1; k <= periods; k++) {
    // Compounding: each boundary charges on the figure plus the charges of the boundaries before it.
    cents += dueCents(showHundredths(figure + cents), latePctOn(addDays(from, 30 * k)), roundsHalfUp(c)) ?? 0n;
  }
  return cents;
}

/** A claim's due: a settled claim's fixed due; a stated claim's bound due; otherwise the greater of the sheet's floor in force on its
 *  date and its figure (see figureCents), with the late charge worked out on that floored figure on top. A correction gains neither floor
 *  nor charge; n/a stays n/a. */
export function claimDueCents(c: Claim, person: Person, override?: RateOverride): bigint | null {
  const figure = figureCents(c, person, override);
  // A statement binds the due as shown, late charge and floor included (see figureCents).
  if (figure === null || c.due !== null || c.stated || isCorrection(c)) return figure;
  const floor = hundredths(floorOn(c.date));
  const floored = figure < floor ? floor : figure;
  return floored + lateCents(c, person, floored);
}

/** A person's due-total, held to the sheet's cap less their cut total (not below 0.00): the figures of their claims that count
 *  (OPEN, PENDING and SETTLED), added up.
 *  When their grade in force today has no rate today it is null (n/a), unless a settled or stated
 *  claim, or one dated under another grade or on or before today (under a rate since ended), keeps a figure:
 *  then it is the sum of the figures there are. */
export function personDueCents(list: Claim[], person: Person): bigint | null {
  const sum = personSumCents(list, person);
  const cap = capCents(list, person);
  return sum === null || cap === null || sum <= cap ? sum : cap;
}

/** How far the sum of a person's figures is above the cap less their cut total: 0 when it is not (or when there is
 *  no cap, or the due-total is n/a). */
export function personExcessCents(list: Claim[], person: Person): bigint {
  const sum = personSumCents(list, person);
  const cap = capCents(list, person);
  return sum === null || cap === null || sum <= cap ? 0n : sum - cap;
}

/** The cap a person's due-total is held to, in cents: the sheet's cap in force on the date of their latest
 *  claim that counts (the sheet's today when none does) less their cut total, not below 0; null when no cap is in force then. */
function capCents(list: Claim[], person: Person): bigint | null {
  let latest = '';
  for (const c of list) if (counts(c) && c.date > latest) latest = c.date;
  const cap = capOn(latest || figureDay());
  if (cap === null) return null;
  const left = hundredths(cap) - personCutCents(person.id);
  return left < 0n ? 0n : left;
}

/** The sum of a person's figures, before the cap: null when it is n/a. */
function personSumCents(list: Claim[], person: Person): bigint | null {
  const counting = list.filter(counts);
  const today = gradeOf(person);
  // A figure is kept by a settled or stated claim, or by one dated under another grade than today's.
  const bound = (c: Claim) => c.stated;
  const keeps = (c: Claim) => c.due !== null || (bound(c) && c.statedDue !== null)
    || (!bound(c) && (gradeOn(person, c.date) !== today || c.date <= figureDay()) && figureCents(c, person) !== null);
  const held = heldParts(person);
  if (rateOf(today) === undefined && !counting.some(keeps) && held.length === 0) return null;
  let cents = 0n;
  for (const c of counting) cents += ownPartCents(c, person) ?? 0n;
  for (const h of held) cents += h.cents;
  return cents;
}

/** A part of a due (in cents): the due times a share divided by 100, rounded half to even (a settled claim's frozen part). */
export function partCents(due: bigint, share: string): bigint {
  const x = due * hundredths(share); // cents × 10000
  const neg = x < 0n;
  const a = neg ? -x : x;
  let r = a / 10000n;
  const rest = a % 10000n;
  if (rest > 5000n || (rest === 5000n && r % 2n === 1n)) r += 1n;
  return neg ? -r : r;
}

/** The part of a claim's due its own person keeps: its due less its holders' parts (n/a stays n/a). */
function ownPartCents(c: Claim, person: Person): bigint | null {
  const due = claimDueCents(c, person);
  if (due === null) return null;
  let cents = due;
  for (const s of c.shares ?? []) {
    const holder = people.list.find((p) => p.id === s.personId);
    if (holder !== undefined) cents -= holderPartCents(c, due, holder, s.share) ?? 0n;
  }
  return cents;
}

/** A holder's part of a claim (in cents): the claim's amount times their share divided by 100, times the
 *  rate of the holder's own grade in force on the claim's date divided by 100, rounded like the claim;
 *  null (0.00) when their grade has no rate. A settled claim keeps its parts as frozen: its fixed due
 *  times their share divided by 100. */
function holderPartCents(c: Claim, due: bigint, holder: Person, share: string): bigint | null {
  if (c.due !== null) return partCents(due, share);
  const pct = rateOn(gradeOn(holder, c.date), c.date, c.id);
  if (pct === undefined) return null;
  const x = hundredths(c.amount) * hundredths(share) * hundredths(pct); // cents × 100000000
  const neg = x < 0n;
  const a = neg ? -x : x;
  let r = a / 100000000n;
  const rest = a % 100000000n;
  if (rest > 50000000n || (rest === 50000000n && (roundsHalfUp(c) || r % 2n === 1n))) r += 1n;
  return neg ? -r : r;
}

/** The parts a person holds of other people's claims that count (see liveClaims): each claim with
 *  their part of it (see holderPartCents), in cents; a claim whose due is n/a, or whose part has no
 *  rate of their grade, gives none. */
function heldParts(person: Person): { claim: Claim; cents: bigint }[] {
  const parts: { claim: Claim; cents: bigint }[] = [];
  for (const c of claims.list) {
    const s = (c.shares ?? []).find((x) => x.personId === person.id);
    if (s === undefined || !counts(c)) continue;
    const owner = people.list.find((p) => p.id === c.personId);
    if (owner === undefined || liveClaims(owner, [c]).length === 0) continue;
    const due = claimDueCents(c, owner);
    if (due === null) continue;
    const cents = holderPartCents(c, due, person, s.share);
    if (cents === null) continue;
    parts.push({ claim: c, cents });
  }
  return parts;
}

export function showDue(cents: bigint | null): string {
  return cents === null ? NA : showHundredths(cents);
}

/** A claim's due-by (yyyy-mm-dd): fixed by the store when the claim was created; later changes to
 *  the terms or the claim's date do not move it. */
export function dueBy(c: Claim): string {
  return c.dueBy;
}

/** The date a claim's lateness is counted from: its due-by plus the grace days of the grade its
 *  person has on the claim's date, in force on that date (none: the due-by itself). */
export function lateFrom(c: Claim, person: Person): string {
  const grace = graceOn(gradeOn(person, c.date), c.date);
  return grace === 0 ? dueBy(c) : addDays(dueBy(c), grace);
}

/** Whether a claim is overdue: it is OPEN or PENDING, not deferred, and its due-by plus its grace
 *  (see lateFrom) is before the sheet's today. */
export function isOverdue(c: Claim, person: Person): boolean {
  return (c.status === 'OPEN' || c.status === 'PENDING') && !isDeferred(c) && lateFrom(c, person) < figureDay();
}

/** The overdue claims among `list` (the claims that count) and their dues added up (a due that is
 *  n/a adds nothing). */
export function overdueOf(list: Claim[], person: Person): { count: number; cents: bigint } {
  let count = 0;
  let cents = 0n;
  for (const c of list) {
    if (!isOverdue(c, person)) continue;
    count++;
    cents += claimDueCents(c, person) ?? 0n;
  }
  return { count, cents };
}

/** The dues of a person's OPEN and PENDING claims that count (from `list`, see liveClaims), split by
 *  the claim's age on the sheet's today (days from its date): 0 to 30, 31 to 60, 61 or more. A claim
 *  dated after today is aged 0 to 30; n/a adds nothing. */
export function agedOf(list: Claim[], person: Person): { upTo30: bigint; upTo60: bigint; over60: bigint } {
  const aged = { upTo30: 0n, upTo60: 0n, over60: 0n };
  for (const c of list) {
    if (c.status !== 'OPEN' && c.status !== 'PENDING') continue;
    const cents = claimDueCents(c, person) ?? 0n;
    const day = figureDay();
    const age = day ? daysBetween(c.date, day) : 0;
    if (age <= 30) aged.upTo30 += cents;
    else if (age <= 60) aged.upTo60 += cents;
    else aged.over60 += cents;
  }
  return aged;
}

/** A person's settled-total and open-total, in cents: the dues of their SETTLED claims that count
 *  (their frozen figures, corrections included), and of their OPEN and PENDING claims that count
 *  (from `list`, see liveClaims). Untrimmed and before the cap, so the two add up to the sum of the
 *  person's figures; a due that is n/a adds nothing. */
export function settledOpenOf(list: Claim[], person: Person): { settled: bigint; open: bigint } {
  const totals = { settled: 0n, open: 0n };
  // A shared claim counts its own person's part here, and each holder's part with the holder.
  const parts = [...list.map((c) => ({ claim: c, cents: ownPartCents(c, person) ?? 0n })), ...heldParts(person)];
  for (const { claim: c, cents } of parts) {
    if (c.status === 'SETTLED') totals.settled += cents;
    else if (c.status === 'OPEN' || c.status === 'PENDING') totals.open += cents;
  }
  return totals;
}

/** The settled figures a person's score counts: the dues of their SETTLED claims that correct
 *  nothing (corrections are left out), in cents. */
export function scoreSettledOf(list: Claim[], person: Person): bigint {
  let cents = 0n;
  for (const c of list) {
    if (c.status === 'SETTLED' && c.corrects === null) cents += claimDueCents(c, person) ?? 0n;
  }
  return cents;
}

/** A score's band against the sheet's whole-number thresholds: HIGH at or above the high one, MID
 *  at or above the mid one, else LOW; '' while either threshold is blank. */
export function bandOf(score: bigint, mid: string, high: string): '' | 'HIGH' | 'MID' | 'LOW' {
  if (mid.trim() === '' || high.trim() === '') return '';
  if (score >= BigInt(high.trim())) return 'HIGH';
  if (score >= BigInt(mid.trim())) return 'MID';
  return 'LOW';
}

/** A person's score: the dues of their counting SETTLED claims that correct nothing (in cents)
 *  divided by 100 (as a figure), minus 5 for every counting overdue claim, rounded half to even to
 *  a whole number. */
export function scoreOf(settledCents: bigint, overdueCount: number): bigint {
  // In cents of a point: settled cents / 100 figures → points are settledCents / 10000.
  const num = settledCents - 50000n * BigInt(overdueCount);
  const den = 10000n;
  let q = num / den;
  let r = num % den;
  if (r < 0n) { q -= 1n; r += den; }
  if (2n * r > den || (2n * r === den && q % 2n !== 0n)) q += 1n;
  return q;
}

/** What `pct` would change if it were the rate of `grade` on every date: how many OPEN and PENDING
 *  claims of people on that grade (the grade in force on the claim's date) would show a different
 *  due, and the differences (new due minus current, n/a counting as 0) added up, in cents. A claim
 *  bound by a statement keeps its figure; a settled one is not counted. Nothing is saved. */
export function previewRate(grade: Grade, pct: string): { count: number; cents: bigint } {
  const override = { grade, pct };
  let count = 0;
  let cents = 0n;
  for (const c of claims.list) {
    if (c.status !== 'OPEN' && c.status !== 'PENDING') continue;
    const person = people.list.find((p) => p.id === c.personId);
    if (person === undefined || gradeOn(person, c.date) !== grade) continue;
    const now = claimDueCents(c, person);
    const then = claimDueCents(c, person, override);
    if (now === then) continue;
    count++;
    cents += (then ?? 0n) - (now ?? 0n);
  }
  return { count, cents };
}
