// The active sheet's rates for each grade (a percent with two decimals, each with an optional
// from-date and to-date), and the dues they give.
import { getJson, postJson } from './api/http';
import { GRADES, people, pendingDay, reviewDay, bound, cents, counted, counts, deferred, divHalfEven, gradeOn, live, type Claim, type Grade, type Person } from './people.svelte';
import { settings, graceOn, capOn, roundingOn, floorOn, latePctOn, sheetTermsOn } from './settings.svelte';
import { session } from './session.svelte';
import { holidays } from './holidays.svelte';
import { shares, sharesOf, type Share } from './shares.svelte';
import { personCutCents } from './pools.svelte';

/** An older version of a rate. `forwardAfter` is null when it applies to every claim, else it is
 *  forward-only: it applies only to claims added after it was saved (a claim's `added` greater). */
export type RateVersion = { version: number; pct: string; to: string | null; forwardAfter: number | null };

/** A rate; `from` is null for a rate that applies from the beginning of time, `to` null for one
 *  with no end (else it applies through that date); `version` its version count (it is the newest
 *  version, the one in force); `forwardAfter` as for a version; `older` its older versions, newest
 *  first. */
export type Rate = { grade: Grade; pct: string; from: string | null; to: string | null; version: number;
  forwardAfter: number | null; older: RateVersion[] };

/** A parent sheet's rates. */
export type Inherited = { sheet: string; rates: Rate[] };

/** Every rate of the sheet, by grade then from-date (the undated one first); and the rates of its
 *  parent sheets, nearest first (up to three levels up). */
export const rates = $state<{ list: Rate[]; inherited: Inherited[] }>({ list: [], inherited: [] });

const PCT = /^(\d+(\.\d{1,2})?|\.\d{1,2})$/;
const DATE = /^\d{4}-\d{2}-\d{2}$/;

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/rates`;
}

function ordered(list: Rate[]): Rate[] {
  return [...list].sort((a, b) =>
    a.grade !== b.grade ? a.grade.localeCompare(b.grade) : (a.from ?? '').localeCompare(b.from ?? ''));
}

/** Re-read the sheet's rates from the store. */
export async function loadRates(sheet: string): Promise<void> {
  const [own, inherited] = await Promise.all([getJson<Rate[]>(base(sheet)), getJson<Inherited[]>(`${base(sheet)}/inherited`)]);
  rates.list = ordered(own);
  rates.inherited = inherited;
}

/** Re-read the rates of the sheet's parent sheets (its parent has changed). */
export async function loadInheritedRates(sheet: string): Promise<void> {
  rates.inherited = await getJson<Inherited[]>(`${base(sheet)}/inherited`);
}

/** Set a grade's rate from a date (blank: from the beginning of time) through a date (blank: no
 *  end), as a new version of the grade's rate for that from-date (the old one kept as an older
 *  version). */
export async function setRate(sheet: string, grade: string, pct: string, from: string, to: string): Promise<void> {
  const p = pct.trim();
  const f = from.trim();
  const t = to.trim();
  if (!GRADES.includes(grade as Grade)) throw new Error('Choose a grade: A, B or C.');
  if (!p) throw new Error('Enter a rate.');
  if (!PCT.test(p)) throw new Error('Enter a rate of 0.00 or more, with up to two decimals.');
  if (f && !DATE.test(f)) throw new Error('Enter the from-date as YYYY-MM-DD.');
  if (t && !DATE.test(t)) throw new Error('Enter the to-date as YYYY-MM-DD.');
  if (t && f && t < f) throw new Error('The to-date cannot be before the from-date.');
  const saved = await postJson<Rate>(base(sheet), { grade, pct: p, from: f, to: t });
  rates.list = ordered([...rates.list.filter((r) => !(r.grade === saved.grade && r.from === saved.from)), saved]);
}

/** Withdraw the newest version of a grade's rate for a from-date (null: from the beginning of
 *  time): the version before it applies again, or with none the rate is gone. Only a steward. */
export async function withdrawRate(sheet: string, grade: Grade, from: string | null): Promise<void> {
  rates.list = ordered(await postJson<Rate[]>(`${base(sheet)}/withdraw`, { grade, from: from ?? '' }));
}

/** Import rates, one grade,rate,from,to per line (from and to may be absent or blank): every line
 *  is checked by the rate form's rules first and none is set when one fails; else each is set in
 *  order. Answers how many were set; the rates are re-read from the store. */
export async function importRates(sheet: string, text: string): Promise<number> {
  const lines = text.split(/\r?\n/).map((l) => l.trim());
  if (!lines.some((l) => l !== '')) throw new Error('Paste at least one rate.');
  const r = await postJson<{ set: number }>(`${base(sheet)}/import`, { text });
  await loadRates(sheet);
  return r.set;
}

/** The grade's rate in force on the date: the sheet's own, else its parent's, then the parent's
 *  parent's, up to three levels up, then (for a cloned sheet) the sheet it was cloned from and so
 *  on, in the order the server lists them in `inherited` (see `ownRateOn`); undefined with none. */
export function rateOn(grade: Grade, date: string | null): string | undefined {
  const own = ownRateOn(rates.list, grade, date);
  if (own !== undefined) return own;
  for (const parent of rates.inherited) {
    const pct = ownRateOn(parent.rates, grade, date);
    if (pct !== undefined) return pct;
  }
  return undefined;
}

/** The grade's rate in force on the date in a list: the one with the latest from-date on or
 *  before it, unless its to-date is before the date; undefined with none. */
function ownRateOn(list: Rate[], grade: Grade, date: string | null): string | undefined {
  let best: Rate | undefined;
  for (const r of list) {
    if (r.grade !== grade) continue;
    if (r.from !== null && (date === null || r.from > date)) continue;
    if (best === undefined || (best.from ?? '') < (r.from ?? '')) best = r;
  }
  if (best === undefined || (best.to !== null && date !== null && best.to < date)) return undefined;
  return best.pct;
}

/** The grade's rate for a claim dated `date` and added as `added` (its place in the order claims
 *  are added): as `rateOn`, but each rate at its newest version that applies to the claim (a
 *  forward-only version applies only to claims added after it was saved); a from-date with no
 *  version that applies to the claim is passed by. */
function claimRateOn(grade: Grade, date: string, added: number): string | undefined {
  const own = ownClaimRateOn(rates.list, grade, date, added);
  if (own !== undefined) return own;
  for (const parent of rates.inherited) {
    const pct = ownClaimRateOn(parent.rates, grade, date, added);
    if (pct !== undefined) return pct;
  }
  return undefined;
}

function applies(v: { forwardAfter: number | null }, added: number): boolean {
  return v.forwardAfter === null || added > v.forwardAfter;
}

function ownClaimRateOn(list: Rate[], grade: Grade, date: string, added: number): string | undefined {
  let best: { from: string | null; v: { pct: string; to: string | null } } | undefined;
  for (const r of list) {
    if (r.grade !== grade) continue;
    if (r.from !== null && r.from > date) continue;
    if (best !== undefined && (r.from ?? '') <= (best.from ?? '')) continue;
    const v = applies(r, added) ? r : (r.older ?? []).find((o) => applies(o, added));
    if (v !== undefined) best = { from: r.from, v };
  }
  if (best === undefined || (best.v.to !== null && best.v.to < date)) return undefined;
  return best.v.pct;
}

/** The policy date in force: the one set, else the sheet's today. */
function policyDate(): string | null {
  return settings.policyDate || session.today;
}

/** Whether a claim dated `date` rounds half up: by the rounding mode in force on its date when one
 *  is; with none, half up when dated before the policy date, else half to even. */
function halfUp(date: string): boolean {
  const mode = roundingOn(date);
  if (mode !== '') return mode === 'half-up';
  const policy = policyDate();
  return policy !== null && date < policy;
}

/** The date a claim rounds by: a correction's is that of the claim it corrects, else its own. */
function roundingDate(c: Claim, p: Person): string {
  if (c.corrects !== null) {
    const corrected = p.claims.find((k) => k.number === c.corrects);
    if (corrected) return corrected.date;
  }
  return c.date;
}

/** The rate figure: an amount (in cents) times a rate, divided by 100, rounded to the cent by the
 *  policy date; null with no rate. The floor is applied first, in `claimDue`, before the late charge. */
function dueCents(amountCents: number, pct: string | undefined, up: boolean): number | null {
  if (pct === undefined) return null;
  // cents × hundredths of a percent = 1/10000 of a cent.
  return roundedHundredth(BigInt(amountCents) * BigInt(cents(pct)), up);
}

/** A correction is a claim with a negative amount. */
export function isCorrection(c: Claim): boolean {
  return cents(c.amount) < 0;
}

/**
 * A claim's due, in cents: the figure fixed when it was settled; else its figure raised to the
 * floor in force on the claim's date, plus the late charge worked out on that floored figure, the figure being live at the
 * rate of the grade its person has in force on the claim's date; while its person's last statement
 * binds it, the due that statement bound (as shown then, late charge and floor included). A correction has no floor and no late
 * charge. Null with no figure.
 */
export function claimDue(c: Claim, p: Person, candidate?: { grade: Grade; pct: string }): number | null {
  if (c.due !== null) return cents(c.due);
  const grade = gradeOn(p, c.date);
  const pct = candidate !== undefined && candidate.grade === grade ? candidate.pct : claimRateOn(grade, c.date, c.added);
  // A statement binds the due as shown then, late charge and floor included: it stays as it is.
  if (bound(c)) return c.statedDue === null ? null : cents(c.statedDue);
  const figure = dueCents(cents(c.amount), pct, halfUp(roundingDate(c, p)));
  if (figure === null) return null;
  if (isCorrection(c)) return figure;
  // The floor is applied first; the late charge is worked out on the floored figure.
  const floored = Math.max(figure, cents(floorOn(c.date)));
  return floored + lateCents(c, floored, session.today);
}

/** The days from one date (YYYY-MM-DD) to another. */
function daysBetween(from: string, to: string): number {
  return Math.round((Date.parse(`${to}T00:00:00Z`) - Date.parse(`${from}T00:00:00Z`)) / 86_400_000);
}

/**
 * A claim's late charge, in cents: when it is overdue, for each full 30 days overdue, the late
 * percent in force on that boundary date (its due-by plus 30, 60, 90 ... days) of its live figure
 * plus the charges of the boundaries before it (compounding), each rounded to the cent by the
 * policy date, the charges added up; a boundary at 0.00 adds nothing. A statement binds it into
 * the claim's due as shown; frozen into the due when the claim is settled.
 */
export function lateCents(c: Claim, figureCents: number, today: string | null): number {
  if (c.waived || !overdue(c, today) || today === null || isCorrection(c)) return 0;
  const by = overdueFrom(c);
  const periods = Math.floor(daysBetween(by, today) / 30);
  const up = halfUp(c.date);
  let total = 0;
  for (let k = 1; k <= periods; k++) {
    const pct = cents(latePctOn(addDays(by, 30 * k)));
    if (pct === 0) continue;
    total += roundedHundredth(BigInt(figureCents + total) * BigInt(pct), up);
  }
  return total;
}

/** A product in 1/10000 of a cent, rounded to the cent half up (`up`) or half to even, symmetric
 *  about zero. */
function roundedHundredth(exact: bigint, halfUp: boolean): number {
  if (exact < 0n) return -roundedHundredth(-exact, halfUp);
  const whole = exact / 10000n;
  const rest = exact % 10000n;
  const up = rest > 5000n || (rest === 5000n && (halfUp || whole % 2n === 1n));
  return Number(up ? whole + 1n : whole);
}

/**
 * A person's due-total, in cents: the sum of their counted claims' (already rounded) figures,
/** A date (YYYY-MM-DD) plus a number of days. */
export function addDays(date: string, days: number): string {
  const d = new Date(`${date}T00:00:00Z`);
  d.setUTCDate(d.getUTCDate() + days);
  return d.toISOString().slice(0, 10);
}

/** The terms-th business day after the date: counting from the day after it, skipping Saturdays,
 *  Sundays and the sheet's holidays (the date itself with terms 0). */
export function businessDaysAfter(date: string, terms: number): string {
  let day = date;
  let counted = 0;
  while (counted < terms) {
    day = addDays(day, 1);
    const dow = new Date(day + 'T00:00:00Z').getUTCDay();
    if (dow !== 0 && dow !== 6 && !holidays.list.includes(day)) counted++;
  }
  return day;
}

/** A claim's due-by, fixed by the server when it was created (the terms-th business day after its date). */
export function dueBy(c: Claim): string {
  return c.dueBy ?? businessDaysAfter(c.date, sheetTermsOn(c.date));
}

/** The day a claim's lateness counts from: its due-by plus the grace in force on its date for its
 *  person's grade on that date (none: the due-by itself). The due-by shown is unchanged. */
export function overdueFrom(c: Claim): string {
  const by = dueBy(c);
  const p = people.list.find((x) => x.id === c.personId);
  const grace = p === undefined ? undefined : graceOn(gradeOn(p, c.date), c.date);
  return grace ? addDays(by, grace) : by;
}

/** A claim is overdue when it is OPEN or PENDING, not deferred, and its due-by (plus any grace) is before the sheet's today. */
export function overdue(c: Claim, today: string | null): boolean {
  return live(c) && !deferred(c, today) && today !== null && overdueFrom(c) < today;
}

/** A claim is review-late when it is in REVIEW, the sheet has a review SLA, and its review day
 *  plus the SLA days is before the sheet's today. */
export function reviewLate(c: Claim, today: string | null): boolean {
  if (c.status !== 'REVIEW' || today === null || settings.reviewSla === '') return false;
  const day = reviewDay(c);
  return day !== null && addDays(day, Number(settings.reviewSla)) < today;
}

/** A claim is pending-late when it is PENDING, the sheet has a pending SLA, and its pending day
 *  (when it last went to PENDING) plus the SLA days is before the sheet's today. */
export function pendingLate(c: Claim, today: string | null): boolean {
  if (c.status !== 'PENDING' || today === null || settings.pendingSla === '') return false;
  const day = pendingDay(c);
  return day !== null && addDays(day, Number(settings.pendingSla)) < today;
}

/** A person's overdue claims that count toward the totals (an unbound OPEN or PENDING claim dated within a hold counts in none). */
export function overdueClaims(p: Person, today: string | null): Claim[] {
  return counted(p).filter((c) => overdue(c, today));
}

/** The sum of the dues of a person's counted overdue claims, in cents (a due of n/a adds nothing). */
export function overdueCents(p: Person, today: string | null): number {
  return overdueClaims(p, today).reduce((sum, c) => sum + (claimDue(c, p) ?? 0), 0);
}

/** A person's due split by age, in cents: the dues of their counted OPEN and PENDING claims by
 *  the days from the claim's date to the sheet's today — 0 to 30 (a claim dated after today
 *  included), 31 to 60, and 61 or more. A due of n/a adds nothing. */
export function agedCents(p: Person, today: string | null): { upTo30: number; upTo60: number; over60: number } {
  const out = { upTo30: 0, upTo60: 0, over60: 0 };
  if (today === null) return out;
  const day31 = addDays(today, -31);
  const day61 = addDays(today, -61);
  for (const c of counted(p).filter(live)) {
    const due = claimDue(c, p) ?? 0;
    if (c.date <= day61) out.over60 += due;
    else if (c.date <= day31) out.upTo60 += due;
    else out.upTo30 += due;
  }
  return out;
}

/**
 * A person's due-total, in cents: the sum of their counted claims' (already rounded) figures,
 * 0 with none. Null (n/a) when the grade they have in force on the sheet's today has no rate on
 * it, unless a counted claim has a figure (fixed, or live at an earlier grade's rate): then it is
 * the sum of the figures there are. A claim shared with others counts its due less their parts; a
 * part of a claim shared with the person counts too (and is a figure).
 */
function figuresDue(p: Person, today: string | null): number | null {
  const list = counted(p);
  const held = heldParts(p);
  if (rateOn(gradeOn(p, today), today) === undefined && !list.some((c) => claimDue(c, p) !== null) && held.length === 0) return null;
  return list.reduce((sum, c) => sum + (ownDue(c, p) ?? 0), 0) + held.reduce((sum, h) => sum + h.part, 0);
}

/**
 * A holder's part of a claim (its due `due`, in cents, owned by `owner`), in cents. A settled claim
 * keeps its parts as frozen: the frozen due times the share divided by 100, rounded half to even.
 * Otherwise it is worked out per holder: the claim's amount times their share divided by 100, times
 * the rate of the holder's own grade in force on the claim's date divided by 100, rounded like the
 * claim; null when their grade has no rate (it counts as 0, and is not a figure).
 */
function partCents(c: Claim, owner: Person, due: number, s: Share): number | null {
  if (c.due !== null) return divHalfEven(due * cents(s.share), 10000);
  const holder = people.list.find((x) => x.id === s.personId);
  if (holder === undefined) return null;
  const pct = claimRateOn(gradeOn(holder, c.date), c.date, c.added);
  if (pct === undefined) return null;
  // cents × hundredths of a share × hundredths of a percent = 1/100000000 of a cent.
  return roundedBy(BigInt(cents(c.amount)) * BigInt(cents(s.share)) * BigInt(cents(pct)), 100000000n,
    halfUp(roundingDate(c, owner)));
}

/** The exact value divided by the divisor, rounded to a whole: half up or half to even. */
function roundedBy(exact: bigint, divisor: bigint, halfUp: boolean): number {
  if (exact < 0n) return -roundedBy(-exact, divisor, halfUp);
  const whole = exact / divisor;
  const rest = (exact % divisor) * 2n;
  const up = rest > divisor || (rest === divisor && (halfUp || whole % 2n === 1n));
  return Number(up ? whole + 1n : whole);
}

/** The claim's due less the parts of the people it is shared with, in cents: what its own person
 *  counts. Null with no figure. */
export function ownDue(c: Claim, p: Person): number | null {
  const due = claimDue(c, p);
  if (due === null) return null;
  return sharesOf(c.id).filter((s) => s.personId !== p.id).reduce((rest, s) => rest - (partCents(c, p, due, s) ?? 0), due);
}

/** The person's parts of the claims shared with them that count (by their own person's rules), with
 *  the claim; a claim of n/a, or a part at a grade with no rate, gives no part. */
export function heldParts(p: Person): { claim: Claim; part: number }[] {
  const out: { claim: Claim; part: number }[] = [];
  for (const s of shares.list) {
    if (s.personId !== p.id) continue;
    const owner = people.list.find((o) => o.id !== p.id && o.claims.some((c) => c.id === s.claimId));
    const claim = owner?.claims.find((c) => c.id === s.claimId);
    if (owner === undefined || claim === undefined || !counts(claim, owner)) continue;
    const due = claimDue(claim, owner);
    const part = due === null ? null : partCents(claim, owner, due, s);
    if (part !== null) out.push({ claim, part });
  }
  return out;
}

/** The cap that holds the person's due-total, in cents: the one in force on the date of their latest
 *  claim that counts (none counting: on the sheet's today); null when there is none. */
function capCents(p: Person): number | null {
  const latest = counted(p).reduce<string | null>((max, c) => (max === null || c.date > max ? c.date : max), null);
  const cap = capOn(latest ?? session.today);
  return cap === '' ? null : cents(cap);
}

/**
 * A person's due-total, in cents, as shown and as every total adds it up: the sum of their
 * figures (see above), held to the cap in force on the date of their latest counting claim less their cut total (not below 0). Null (n/a) is
 * not capped.
 */
export function personDue(p: Person, today: string | null): number | null {
  const sum = figuresDue(p, today);
  const cap = capCents(p);
  return sum === null || cap === null ? sum : Math.min(sum, Math.max(cap - Number(personCutCents(p.id)), 0));
}

/** A person's excess, in cents: how much of the sum of their figures the cap held back (the cap
 *  less their cut total, not below 0, as in their due-total); 0 otherwise. */
export function personExcess(p: Person, today: string | null): number {
  const sum = figuresDue(p, today);
  const cap = capCents(p);
  return sum === null || cap === null ? 0 : Math.max(sum - Math.max(cap - Number(personCutCents(p.id)), 0), 0);
}

/**
 * A person's settled figure over their SETTLED claims dated within the 90 days up to and
 * including the day, in cents: each claim at its frozen figure (a due of n/a adds nothing).
 */
export function recentSettledCents(p: Person, today: string | null): number {
  if (today === null) return 0;
  const from = addDays(today, -89);
  return p.claims
    .filter((c) => c.status === 'SETTLED' && from <= c.date && c.date <= today)
    .reduce((sum, c) => sum + (claimDue(c, p) ?? 0), 0);
}

/**
 * A person's settled-total, in cents: the dues (frozen figures, corrections included) of their
 * SETTLED claims that count, less the parts of those they are shared with, plus their parts of the
 * SETTLED claims shared with them. A due of n/a adds nothing.
 */
export function settledCents(p: Person): number {
  return counted(p).filter((c) => c.status === 'SETTLED').reduce((sum, c) => sum + (ownDue(c, p) ?? 0), 0)
    + heldParts(p).filter((h) => h.claim.status === 'SETTLED').reduce((sum, h) => sum + h.part, 0);
}

/**
 * A person's open-total, in cents: the dues of their OPEN and PENDING claims that count (held,
 * deferred and retired-and-excluded claims left out, as from the due-total). With the
 * settled-total it adds up to the due-total before the cap. Shared claims count as in the settled-total.
 */
export function openCents(p: Person): number {
  return counted(p).filter(live).reduce((sum, c) => sum + (ownDue(c, p) ?? 0), 0)
    + heldParts(p).filter((h) => live(h.claim)).reduce((sum, h) => sum + h.part, 0);
}

/**
 * A preview of a candidate rate for a grade on every date: how many OPEN and PENDING claims of
 * people on that grade (the grade in force on the claim's date) would show a different due, and
 * the sum of the differences (new due minus current due), in cents. A claim bound by a statement
 * does not change. Nothing is saved.
 */
export function previewRate(grade: string, pct: string): { count: number; diffCents: number } {
  const p = pct.trim();
  if (!GRADES.includes(grade as Grade)) throw new Error('Choose a grade: A, B or C.');
  if (!p) throw new Error('Enter a rate.');
  if (!PCT.test(p)) throw new Error('Enter a rate of 0.00 or more, with up to two decimals.');
  const candidate = { grade: grade as Grade, pct: p };
  let count = 0;
  let diffCents = 0;
  for (const person of people.list) {
    for (const c of person.claims) {
      if (!live(c) || bound(c) || gradeOn(person, c.date) !== candidate.grade) continue;
      const now = claimDue(c, person);
      const next = claimDue(c, person, candidate);
      if (now === next) continue; // a due of n/a shows as different from any figure
      count++;
      diffCents += (next ?? 0) - (now ?? 0);
    }
  }
  return { count, diffCents };
}

/** A person's score: their settled figure (SETTLED claims that correct nothing) divided by 100, minus 5 for each of their counted overdue
 *  claims, rounded half to even to a whole number. Worked in cents (10000 cents is 1 point). */
/** A person's score band while both score thresholds are set: HIGH at or above the high one, MID at
 *  or above the mid one, else LOW; '' while either is blank. */
export function scoreBand(score: number, mid: string, high: string): '' | 'HIGH' | 'MID' | 'LOW' {
  if (mid.trim() === '' || high.trim() === '') return '';
  if (score >= Number(high)) return 'HIGH';
  if (score >= Number(mid)) return 'MID';
  return 'LOW';
}

/** The settled figure a score counts, in cents: the dues of a person's counted SETTLED claims that
 *  correct nothing (corrections left out). */
function scoreSettledCents(p: Person): number {
  return counted(p).filter((c) => c.status === 'SETTLED' && c.corrects === null).reduce((sum, c) => sum + (claimDue(c, p) ?? 0), 0);
}

export function personScore(p: Person, today: string | null): number {
  return divHalfEven(scoreSettledCents(p) - 50000 * overdueClaims(p, today).length, 10000) + 0;
}
