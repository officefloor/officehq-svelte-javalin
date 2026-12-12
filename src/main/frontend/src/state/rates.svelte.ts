// The active sheet's rates for each grade (a percent, two decimals, each in force from its
// from-date through its to-date, when it has one), its ancestors' rates (a grade with no rate in
// force on a date takes its parent sheet's, then the parent's parent's, up to three levels up, then
// for a cloned sheet the rates of the sheet it was cloned from, and so on up its chain), and
// the dues they give.
// Loaded with the sheet's people (people.svelte.ts).
import { getJson, postJson } from '../api/http';
import { cents, money, claims, claimsOf, counts, isCorrection, isOpen, isBound, isDeferred, tagsOf, personTagsOf, type Claim } from './claims.svelte';
import { people, poolMemberRetired, poolMemberHeld, type Grade, type Person } from './people.svelte';
import { pools, personCutCents } from './pools.svelte';
import { gradeOn, gradeNow } from './grades';
import { crews, type Crew } from './crews.svelte';
import { sheetToday } from './session.svelte';
import { latePctOn, floorOn, policyDate, settingNow, settingOn, graceOn, roundingModeOn, settings } from './settings.svelte';

export interface Rate {
  grade: Grade;
  pct: string; // two decimals, e.g. "12.50"
  /** In force from this date (yyyy-mm-dd); null: from the beginning of time. */
  from: string | null;
  /** Applies through this date (yyyy-mm-dd); null: no end. */
  to: string | null;
  /** How many versions the rate has: setting a rate for a grade and from-date that already has one
   *  adds a version; the newest (this one) is the one in force. */
  version: number;
  /** Forward-only (saved with a from-date on or after the sheet's today): the highest claim id when
   *  it was saved; it applies only to claims with a higher id. null: applies to every claim. */
  after: number | null;
  /** Its older versions, newest first: a claim this version does not apply to takes the newest one
   *  that does. */
  older: RateVersion[];
}

/** An older version of a rate. */
export interface RateVersion {
  pct: string;
  to: string | null;
  after: number | null;
}

/** Whether a rate version applies to the claim `claimId`. */
function appliesTo(v: { after: number | null }, claimId: number): boolean {
  return v.after === null || claimId > v.after;
}

/** One level's rates as they apply to the claim `claimId`: a forward-only version saved after the
 *  claim was added gives way to its newest older version that applies; with none, it is left out. */
function forClaim(list: Rate[], claimId: number): Rate[] {
  const out: Rate[] = [];
  for (const r of list) {
    if (appliesTo(r, claimId)) {
      out.push(r);
      continue;
    }
    const v = r.older.find((o) => appliesTo(o, claimId));
    if (v) out.push({ ...r, pct: v.pct, to: v.to, after: v.after });
  }
  return out;
}

/** `list` the sheet's own rates; `inherited` its ancestors' rates, one list per level, nearest first. */
export const rates = $state({ sheet: '', list: [] as Rate[], inherited: [] as Rate[][] });

/** A percent the server accepts: 0 or more, up to two decimals. */
export const PCT = /^(\d{1,7}(\.\d{1,2})?|\.\d{1,2})$/;

/** Shown for a due whose grade has no rate. */
export const NA = 'n/a';

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/rates`;
}

export function fetchRates(sheet: string): Promise<Rate[]> {
  return getJson<Rate[]>(base(sheet));
}

/** The rates of the sheet's ancestors, one list per level, nearest first. */
export function fetchInherited(sheet: string): Promise<Rate[][]> {
  return getJson<Rate[][]>(`${base(sheet)}/inherited`);
}

/** Re-reads the active sheet's ancestors' rates (after its parent changes). */
export async function reloadInherited(): Promise<void> {
  const sheet = rates.sheet;
  const inherited = await fetchInherited(sheet);
  if (rates.sheet === sheet) rates.inherited = inherited;
}

/** Sets a grade's rate from a from-date (blank: from the beginning of time) through a to-date
 *  (blank: no end). When the grade already has a rate for that from-date, it is kept as an older
 *  version and this one, the newest, is in force. */
export async function setRate(grade: Grade, pct: string, from: string, to: string): Promise<void> {
  const sheet = rates.sheet;
  const saved = await postJson<Rate>(base(sheet), { grade, pct, from, to });
  if (rates.sheet !== sheet) return;
  const i = rates.list.findIndex((r) => r.grade === saved.grade && r.from === saved.from);
  if (i >= 0) rates.list[i] = saved;
  else rates.list.push(saved);
}

/** Withdraws (a steward) the newest version of a grade's rate for a from-date (null: from the
 *  start): the version before it, when there is one, is in force again; with none the rate is gone. */
export async function withdrawRate(grade: Grade, from: string | null): Promise<void> {
  const sheet = rates.sheet;
  const done = await postJson<{ rate: Rate | null }>(`${base(sheet)}/withdraw`, { grade, from: from ?? '' });
  if (rates.sheet !== sheet) return;
  const i = rates.list.findIndex((r) => r.grade === grade && r.from === from);
  if (done.rate) {
    if (i >= 0) rates.list[i] = done.rate;
    else rates.list.push(done.rate);
  } else if (i >= 0) {
    rates.list.splice(i, 1);
  }
}

/** Imports lines of grade,rate,from,to: every line is checked first and, when all pass, each is
 *  set in order as the rate form sets it. Resolves to how many were set. */
export async function importRates(text: string): Promise<number> {
  const sheet = rates.sheet;
  const done = await postJson<{ set: number; rates: Rate[] }>(
    `/api/sheets/${encodeURIComponent(sheet)}/rates-import`,
    { text },
  );
  if (rates.sheet === sheet) {
    for (const saved of done.rates) {
      const i = rates.list.findIndex((r) => r.grade === saved.grade && r.from === saved.from);
      if (i >= 0) rates.list[i] = saved;
      else rates.list.push(saved);
    }
  }
  return done.set;
}

/** What a candidate rate for a grade would move: how many OPEN and PENDING claims would show a
 *  different due, and the sum of new due minus current due (two decimals). */
export interface RatePreview {
  count: number;
  diff: string;
}

/** Previews a candidate rate for a grade on every date; nothing is saved. */
export function previewRate(grade: Grade, pct: string): Promise<RatePreview> {
  const q = new URLSearchParams({ grade, pct });
  return getJson<RatePreview>(`${base(rates.sheet)}/preview?${q}`);
}

/** Of one level's rates, the grade's rate whose from-date is the latest on or before `date` (a
 *  rate with no from-date applies from the beginning of time), whether or not it has ended; null
 *  when there is none. */
function latestRate(list: Rate[], grade: Grade, date: string): Rate | null {
  let best: Rate | null = null;
  for (const r of list) {
    if (r.grade !== grade || (r.from !== null && r.from > date)) continue;
    if (best === null || (best.from ?? '') < (r.from ?? '')) best = r;
  }
  return best;
}

/** The sheet's own rates, then each ancestor's, nearest first. */
function levels(): Rate[][] {
  return [rates.list, ...rates.inherited];
}

/** The grade's rate in force on `date`: on the sheet, the one whose from-date is the latest on or
 *  before it, unless its to-date is before `date`; with none, the nearest ancestor's; null when no
 *  level has one. With `claimId`, the rate for that claim: forward-only rates saved after it was
 *  added are left out; without, the rate in force whatever the claim. */
export function rateOn(grade: Grade, date: string, claimId?: number): string | null {
  for (const all of levels()) {
    const list = claimId === undefined ? all : forClaim(all, claimId);
    const best = latestRate(list, grade, date);
    if (best !== null && (best.to === null || best.to >= date)) return best.pct;
  }
  return null;
}

/** Whether the grade has no rate in force on `date` because a rate that would apply then (on some
 *  level) ended (its to-date) before it. */
function rateEnded(grade: Grade, date: string): boolean {
  return rateOn(grade, date) === null && levels().some((list) => latestRate(list, grade, date) !== null);
}

/** The grade's rate in force on the sheet's today. */
export function rateOf(grade: Grade): string | null {
  return rateOn(grade, sheetToday());
}

/** How a claim's figures round: half up, or half to even. */
type Rounding = 'half-up' | 'half-even';

/** How a claim rounding by `date` rounds: by the rounding mode in force on that date when there is
 *  one; else half up before the sheet's policy date, half to even on or after it. */
function roundingOn(date: string): Rounding {
  const set = roundingModeOn(date);
  if (set === 'half-up' || set === 'half-even') return set;
  return date < policyDate() ? 'half-up' : 'half-even';
}

/** The date a claim rounds by: its own, or for a correction the date of the claim (of the same
 *  person) it corrects. */
function roundingDate(claim: Claim): string {
  if (claim.corrects === null) return claim.date;
  const corrected = claimsOf(claim.personId).find((c) => c.number === claim.corrects);
  return corrected?.date ?? claim.date;
}

/** A non-negative product of cents × hundredths-of-a-percent, divided by 10000 and rounded. */
function rounded(product: bigint, rounding: Rounding): bigint {
  const whole = product / 10000n;
  const rest = product % 10000n;
  if (rest > 5000n || (rest === 5000n && (rounding === 'half-up' || whole % 2n === 1n))) return whole + 1n;
  return whole;
}

/** amount × rate / 100 in whole cents, rounded half up or half to even (a negative amount rounds
 *  like its positive); null when there is no rate. Exact integer arithmetic: cents ×
 *  hundredths-of-a-percent, divided by 10000. */
function dueCents(amountCents: number, pct: string | null, rounding: Rounding): bigint | null {
  if (pct === null) return null;
  if (amountCents < 0) return -(dueCents(-amountCents, pct, rounding) as bigint);
  return rounded(BigInt(amountCents) * BigInt(cents(pct)), rounding);
}

function shown(c: bigint | null): string {
  return c === null ? NA : money(Number(c));
}

/** Whether a claim keeps a figure of its own, whatever the rates: a settled due, or the figure a
 *  statement bound it to. */
function keepsFigure(claim: Claim): boolean {
  return claim.settledDue !== null || (isBound(claim) && claim.statedDue !== null);
}

/** A rate figure (before its late charge) raised to the sheet's floor in force on the claim's date `date`; null (no rate) stays null. */
function floored(due: bigint | null, date: string): bigint | null {
  if (due === null) return null;
  const floor = BigInt(cents(floorOn(date)));
  return due < floor ? floor : due;
}

/** The full 30 days an open (OPEN or PENDING) claim is overdue on the sheet's today; 0 when it is not overdue. */
function latePeriods(claim: Claim): number {
  if (!isOverdue(claim)) return 0;
  const days = (Date.parse(`${sheetToday()}T00:00:00Z`) - Date.parse(`${lateFrom(claim)}T00:00:00Z`)) / 86_400_000;
  return Math.floor(days / 30);
}

/** `date` (yyyy-mm-dd) plus `days` days. */
function plusDays(date: string, days: number): string {
  return new Date(Date.parse(`${date}T00:00:00Z`) + days * 86_400_000).toISOString().slice(0, 10);
}

/** A figure with its late charge on top: for every full 30 days the claim is overdue, the late
 *  percent in force on that boundary date (its due-by plus its grace plus 30, 60, 90 ... days) of the figure plus the
 *  charges of the boundaries before it (compounding), each rounded like the claim, added up; a boundary at 0.00 adds nothing. Never bound by a statement: it
 *  follows today. */
function withLateCharge(claim: Claim, figure: bigint | null): bigint | null {
  // A correction has no late charge, nor has a claim whose late charge was waived.
  const n = isCorrection(claim) || claim.waived ? 0 : latePeriods(claim);
  if (figure === null || n === 0) return figure;
  const rounding = roundingOn(claim.date);
  let total = figure;
  for (let k = 1; k <= n; k++) {
    const pct = BigInt(cents(latePctOn(plusDays(lateFrom(claim), 30 * k))));
    if (pct === 0n) continue;
    const product = total * pct;
    total += product < 0n ? -rounded(-product, rounding) : rounded(product, rounding);
  }
  return total;
}

/** A claim's figure in whole cents: its settled due (late charge and floor frozen in), the figure
 *  its person's last statement bound it to (late charge and floor included), or the greater of the
 *  sheet's floor in force on the claim's date and its due at the rate in force on the claim's date
 *  for the person's grade on that date, with its late charge (worked out on that floored figure) on
 *  top when overdue; null when it has none.
 *  A correction has no late charge and no floor. */
export function claimDueCents(claim: Claim, person: Person): bigint | null {
  const grade = gradeOn(person, claim.date);
  if (claim.settledDue !== null) return BigInt(cents(claim.settledDue));
  // A bound claim shows the figure its person's last statement bound it to, late charge and floor
  // included: its late charge no longer follows the sheet's today.
  if (isBound(claim)) return claim.statedDue === null ? null : BigInt(cents(claim.statedDue));
  const rounding = roundingOn(roundingDate(claim));
  const base = dueCents(cents(claim.amount), rateOn(grade, claim.date, claim.id), rounding);
  // The floor applies first; the late charge is worked out on the floored figure.
  return withLateCharge(claim, isCorrection(claim) ? base : floored(base, claim.date));
}

/** A claim's kept figure (settled or stated), or its due at the rate in force on the claim's date. */
export function claimDue(claim: Claim, person: Person): string {
  return shown(claimDueCents(claim, person));
}

/** A share's frozen part of a settled claim's figure in whole cents: the settled due times the
 *  share / 100, rounded half to even. */
function frozenPartCents(figure: bigint, share: string): bigint {
  return halfEven(figure * BigInt(cents(share)), 10000n);
}

/** `product` / `divisor`, rounded half up or half to even (a negative product rounds like its positive). */
function roundedBy(product: bigint, divisor: bigint, rounding: Rounding): bigint {
  if (product < 0n) return -roundedBy(-product, divisor, rounding);
  const whole = product / divisor;
  const rest = (product % divisor) * 2n;
  if (rest > divisor || (rest === divisor && (rounding === 'half-up' || whole % 2n === 1n))) return whole + 1n;
  return whole;
}

/** A holder's part of a claim in whole cents. A settled claim keeps its parts frozen (its settled
 *  due times the share / 100, rounded half to even). Otherwise the claim's amount times the share /
 *  100, times the rate of the holder's own grade in force on the claim's date / 100, rounded like
 *  the claim; null (a part of 0.00) when that grade has no rate. `figure` is the claim's figure. */
function partCents(claim: Claim, figure: bigint, s: { personId: number; share: string }): bigint | null {
  if (claim.settledDue !== null) return frozenPartCents(figure, s.share);
  const holder = people.list.find((p) => p.id === s.personId);
  if (!holder) return null;
  const pct = rateOn(gradeOn(holder, claim.date), claim.date, claim.id);
  if (pct === null) return null;
  const product = BigInt(cents(claim.amount)) * BigInt(cents(s.share)) * BigInt(cents(pct));
  return roundedBy(product, 100_000_000n, roundingOn(roundingDate(claim)));
}

/** What a counted claim's figure leaves its own person once each holder has taken their part;
 *  null when it has no figure. */
function ownCents(claim: Claim, person: Person): bigint | null {
  const figure = claimDueCents(claim, person);
  if (figure === null) return null;
  return (claim.shares ?? []).reduce((rest, s) => rest - (partCents(claim, figure, s) ?? 0n), figure);
}

/** The parts a person holds of other people's claims that count (of one kind: all, SETTLED, or
 *  OPEN and PENDING), in whole cents; null when they hold no part of a claim with a figure (a part
 *  their grade has no rate for is none). */
function heldPartsCents(person: Person, kind: 'all' | 'settled' | 'open' = 'all'): bigint | null {
  let total: bigint | null = null;
  for (const c of claims.list) {
    const share = (c.shares ?? []).find((s) => s.personId === person.id);
    if (share === undefined || !counts(c)) continue;
    if (kind === 'settled' && c.status !== 'SETTLED') continue;
    if (kind === 'open' && !isOpen(c)) continue;
    const owner = people.list.find((p) => p.id === c.personId);
    const figure = owner ? claimDueCents(c, owner) : null;
    if (figure === null) continue;
    const part = partCents(c, figure, share);
    if (part === null) continue;
    total = (total ?? 0n) + part;
  }
  return total;
}

/** The sum of a person's counted claims' figures, each less the parts its holders take, plus the
 *  parts they hold of other people's counted claims (a claim with no figure adds
 *  nothing). n/a when their grade has no rate on the sheet's today, unless a counted claim keeps a
 *  figure (settled, stated, due at another grade: the one in force on the claim's date, or due at
 *  a rate when the grade's rate has run out by today) or they hold a part of a claim with a figure. */
function figuresCents(person: Person): bigint | null {
  const counted = claimsOf(person.id).filter(counts);
  const now = gradeNow(person);
  const ended = rateEnded(now, sheetToday());
  // A due at another grade (the one in force on the claim's date), or any due once the grade's
  // rate has run out by today, is a figure of its own too.
  const ownFigure = (c: Claim) =>
    keepsFigure(c) || ((ended || gradeOn(person, c.date) !== now) && claimDueCents(c, person) !== null);
  const held = heldPartsCents(person);
  if (rateOf(now) === null && !counted.some(ownFigure) && held === null) return null;
  return counted.reduce((sum, c) => sum + (ownCents(c, person) ?? 0n), held ?? 0n);
}

/** The sheet's cap in force on `date`, in whole cents; null when there is none. */
function capCents(date: string): bigint | null {
  const cap = settingOn('cap', date);
  return cap ? BigInt(cents(cap)) : null;
}

/** The date a person's cap is taken on: that of their latest claim that counts, else the sheet's today. */
function capDate(person: Person): string {
  let latest = '';
  for (const c of claimsOf(person.id)) {
    if (counts(c) && c.date > latest) latest = c.date;
  }
  return latest || sheetToday();
}

/** The cap a person's due-total is held to, in whole cents: the sheet's cap in force on the date of
 *  their latest claim that counts, less their cut total (the cap covers the due-total plus the cut
 *  total), not below 0.00; null when there is no cap. */
function personCapCents(person: Person): bigint | null {
  const cap = capCents(capDate(person));
  if (cap === null) return null;
  const cuts = personCutCents(pools.list, settings.values['pot'] ?? '', poolMemberRetired, poolMemberHeld);
  const left = cap - BigInt(cuts.get(person.id) ?? 0);
  return left < 0n ? 0n : left;
}

/** A person's due-total held to the sheet's cap less their cut total: that when their figures add up
 *  to more (an n/a is not capped). Everything that adds up due-totals adds these. */
export function personDueCents(person: Person): bigint | null {
  const sum = figuresCents(person);
  const cap = personCapCents(person);
  return sum === null || cap === null || sum <= cap ? sum : cap;
}

export function personDue(person: Person): string {
  return shown(personDueCents(person));
}

/** What a person's figures add up to above the sheet's cap less their cut total; 0.00 when not above it (or n/a). */
export function personExcess(person: Person): string {
  const sum = figuresCents(person);
  const capped = personDueCents(person);
  return shown(sum === null || capped === null ? 0n : sum - capped);
}

/** A person's patrons' shares in hundredths, in the order they were named: 100.00 split equally,
 *  each share rounded half to even, the remainder (100.00 minus the shares added up) going to the
 *  first-named patron. Patrons no longer on the sheet are left out. */
export function patronShares(person: Person, everyone: Person[]): { patron: Person; share: bigint }[] {
  const patrons = person.patrons
    .map((id) => everyone.find((p) => p.id === id))
    .filter((p): p is Person => p !== undefined);
  if (patrons.length === 0) return [];
  const n = BigInt(patrons.length);
  const each = halfEven(10000n, n);
  const shares = patrons.map((patron) => ({ patron, share: each }));
  shares[0].share += 10000n - each * n;
  return shares;
}

/** n / d rounded half to even (d > 0). */
function halfEven(n: bigint, d: bigint): bigint {
  const neg = n < 0n;
  const a = neg ? -n : n;
  const q = a / d;
  const r2 = (a % d) * 2n;
  const out = r2 > d || (r2 === d && q % 2n === 1n) ? q + 1n : q;
  return neg ? -out : out;
}

/** A person's backing: the sum over their patrons of the patron's figure (their settled figures,
 *  each frozen when settled, over their SETTLED claims dated within the 90 days up to and including
 *  the sheet's today) times the patron's share / 100, rounded half to even; 0.00 with none. */
export function personBacking(person: Person, everyone: Person[]): string {
  const since = plusDays(sheetToday(), -89);
  const total = patronShares(person, everyone).reduce((sum, { patron, share }) => {
    const figure = claimsOf(patron.id)
      .filter((c) => c.status === 'SETTLED' && c.settledDue !== null && c.date >= since && c.date <= sheetToday())
      .reduce((s, c) => s + BigInt(cents(c.settledDue!)), 0n);
    return sum + figure * share;
  }, 0n);
  return shown(halfEven(total, 10000n));
}

/** A tag's due-total: the figures of the claims that count which carry the tag, or whose person
 *  carries it (each claim once), over everyone given (a claim with no figure adds nothing). */
export function tagDueTotal(tag: string, everyone: Person[]): string {
  return shown(
    everyone.reduce(
      (sum, p) =>
        claimsOf(p.id)
          .filter((c) => counts(c) && (personTagsOf(p).includes(tag) || tagsOf(c).includes(tag)))
          .reduce((s, c) => s + (claimDueCents(c, p) ?? 0n), sum),
      0n,
    ),
  );
}

/** The due of the claims dated in a calendar month (yyyy-mm) that count, across everyone. */
export function monthDueTotal(month: string, everyone: Person[]): string {
  return shown(
    everyone.reduce(
      (sum, p) =>
        claimsOf(p.id)
          .filter((c) => counts(c) && c.date.slice(0, 7) === month)
          .reduce((s, c) => s + (claimDueCents(c, p) ?? 0n), sum),
      0n,
    ),
  );
}

/** Every person's due-total added up; a person whose due-total is n/a is skipped. */
export function dueTotal(people: Person[]): string {
  return shown(peopleDueCents(people));
}

function peopleDueCents(everyone: Person[]): bigint {
  return everyone.reduce((sum, p) => sum + (personDueCents(p) ?? 0n), 0n);
}

/** A crew's lead and members as they stand on the sheet now. */
export function crewPeople(crew: Crew): Person[] {
  const ids = [crew.lead.personId, ...crew.members.map((m) => m.personId)];
  return people.list.filter((p) => ids.includes(p.id));
}

/** A crew's due-total: the due-totals of its lead and members added up. */
export function crewDueTotal(crew: Crew): string {
  return dueTotal(crewPeople(crew));
}

/** The due-totals of the crews a person leads, added up; blank when they lead none. */
export function leadCrewTotal(person: Person): string {
  const led = crews.list.filter((c) => c.lead.personId === person.id);
  if (led.length === 0) return '';
  return shown(led.reduce((sum, c) => sum + peopleDueCents(crewPeople(c)), 0n));
}

/** A claim's due-by (yyyy-mm-dd), fixed by the server when the claim was created or set by a steward. */
export function dueBy(claim: Claim): string {
  return claim.dueBy;
}

/** The date a claim is late from: its due-by plus the grace days in force on the claim's date for
 *  the grade its person has on that date (none when blank). The due-by shown is unchanged. */
export function lateFrom(claim: Claim): string {
  const person = people.list.find((p) => p.id === claim.personId);
  const grace = person ? graceOn(gradeOn(person, claim.date), claim.date) : null;
  return grace === null ? dueBy(claim) : plusDays(dueBy(claim), grace);
}

/** A claim is overdue when it is open (OPEN or PENDING), not deferred, and its due-by plus its
 *  grace is before the sheet's today. */
export function isOverdue(claim: Claim): boolean {
  return isOpen(claim) && !isDeferred(claim) && lateFrom(claim) < sheetToday();
}

/** A person's overdue claims that count: how many, and their figures added up (a
 *  claim with no figure adds nothing). */
function overdueOf(person: Person): { count: number; cents: bigint } {
  const overdue = claimsOf(person.id).filter((c) => counts(c) && isOverdue(c));
  return {
    count: overdue.length,
    cents: overdue.reduce((sum, c) => sum + (claimDueCents(c, person) ?? 0n), 0n),
  };
}

export function personOverdueCount(person: Person): number {
  return overdueOf(person).count;
}

export function personOverdueTotal(person: Person): string {
  return shown(overdueOf(person).cents);
}

export function overdueCount(people: Person[]): number {
  return people.reduce((n, p) => n + overdueOf(p).count, 0);
}

export function overdueTotal(people: Person[]): string {
  return shown(people.reduce((sum, p) => sum + overdueOf(p).cents, 0n));
}

/** A person's figures of their counted claims of one kind: SETTLED ones (at their frozen figures,
 *  corrections included) or OPEN and PENDING ones (a claim with no figure adds nothing). The two
 *  add up to the person's due-total before the cap. */
function splitCents(person: Person, settled: boolean): bigint {
  return claimsOf(person.id)
    .filter((c) => counts(c) && (settled ? c.status === 'SETTLED' : isOpen(c)))
    .reduce((sum, c) => sum + (ownCents(c, person) ?? 0n), heldPartsCents(person, settled ? 'settled' : 'open') ?? 0n);
}

export function personSettledTotal(person: Person): string {
  return shown(splitCents(person, true));
}

export function personOpenTotal(person: Person): string {
  return shown(splitCents(person, false));
}

/** A person's settled-total in cents. */
export function personSettledCents(person: Person): bigint {
  return splitCents(person, true);
}

/** A person's open-total in cents. */
export function personOpenCents(person: Person): bigint {
  return splitCents(person, false);
}

/** The sheet's settled-total: everyone's settled-total added up, less the highest and the lowest
 *  when there are three or more people. */
export function sheetSettledTotal(people: Person[]): string {
  return shown(trimmedSum(people.map((p) => splitCents(p, true))));
}

/** The sheet's open-total: everyone's open-total added up, less the highest and the lowest when
 *  there are three or more people. */
export function sheetOpenTotal(people: Person[]): string {
  return shown(trimmedSum(people.map((p) => splitCents(p, false))));
}

/** Adds up figures, leaving out the single highest and single lowest when there are three or more. */
export function trimmedSum(figures: bigint[]): bigint {
  const sum = figures.reduce((a, b) => a + b, 0n);
  if (figures.length < 3) return sum;
  let lo = figures[0];
  let hi = figures[0];
  for (const f of figures) {
    if (f < lo) lo = f;
    if (f > hi) hi = f;
  }
  return sum - lo - hi;
}

/** The sheet's due-total: every person's due-total added up (n/a skipped, it is no figure), less
 *  the highest and the lowest when three or more people have one. */
export function sheetDueTotal(people: Person[]): string {
  return shown(trimmedSum(people.map(personDueCents).filter((c): c is bigint => c !== null)));
}

/** The sheet's overdue-total: every person's overdue-total added up, less the highest and the
 *  lowest when there are three or more people. */
export function sheetOverdueTotal(people: Person[]): string {
  return shown(trimmedSum(people.map((p) => overdueOf(p).cents)));
}

/** Each person's overdue-total in cents, in list order. */
export function personOverdueCents(person: Person): bigint {
  return overdueOf(person).cents;
}

/** The age buckets a person's due is split by: the days from a claim's date to the sheet's today. */
export type AgeBucket = '0-30' | '31-60' | '61';

/** A claim's age bucket on the sheet's today; a claim dated after today is 0 to 30 days old. */
function ageBucket(claim: Claim): AgeBucket {
  const days = (Date.parse(`${sheetToday()}T00:00:00Z`) - Date.parse(`${claim.date}T00:00:00Z`)) / 86_400_000;
  return days <= 30 ? '0-30' : days <= 60 ? '31-60' : '61';
}

/** A person's due of their OPEN and PENDING claims that count, in one age bucket (a claim with no
 *  figure adds nothing). */
function agedDueCents(person: Person, bucket: AgeBucket): bigint {
  return claimsOf(person.id)
    .filter((c) => counts(c) && isOpen(c) && ageBucket(c) === bucket)
    .reduce((sum, c) => sum + (claimDueCents(c, person) ?? 0n), 0n);
}

/** A person's due in one age bucket. */
export function personAgedDue(person: Person, bucket: AgeBucket): string {
  return shown(agedDueCents(person, bucket));
}

/** The sheet's due in one age bucket: every person's age bucket added up (not trimmed). */
export function sheetAgedDue(people: Person[], bucket: AgeBucket): string {
  return shown(people.reduce((sum, p) => sum + agedDueCents(p, bucket), 0n));
}

/** A person's score: their settled figures (the due of their SETTLED claims that count) divided by
 *  100, minus 5 for every overdue claim of theirs that counts, rounded half to even to a whole
 *  number. Exact integer arithmetic on cents. */
export function personScore(person: Person): string {
  // In ten-thousandths of a point: settled cents / 100 (to units) / 100 (score) = cents / 10000.
  // The score's settled figures leave out corrections: only SETTLED claims that correct nothing.
  const settledCents = claimsOf(person.id)
    .filter((c) => counts(c) && c.status === 'SETTLED' && c.corrects === null)
    .reduce((sum, c) => sum + (claimDueCents(c, person) ?? 0n), 0n);
  const scaled = settledCents - 50000n * BigInt(overdueOf(person).count);
  const negative = scaled < 0n;
  const magnitude = negative ? -scaled : scaled;
  let whole = magnitude / 10000n;
  const rest = magnitude % 10000n;
  if (rest > 5000n || (rest === 5000n && whole % 2n === 1n)) whole += 1n;
  return whole === 0n ? '0' : `${negative ? '-' : ''}${whole}`;
}

/** A person's score band while both score thresholds are set: HIGH at or above the high one, MID at
 *  or above the mid one, else LOW; '' while either is blank. */
export function personBand(person: Person): string {
  const mid = (settings.values['score-mid'] ?? '').trim();
  const high = (settings.values['score-high'] ?? '').trim();
  if (mid === '' || high === '') return '';
  const score = BigInt(personScore(person));
  if (score >= BigInt(high)) return 'HIGH';
  if (score >= BigInt(mid)) return 'MID';
  return 'LOW';
}
