import { getJson, postJson } from './http';
import { cents, correction, counts, isOpen, lateFrom, money, overdue, type Claim } from './claims';
import { gradeOn, type Grade, type GradeFrom } from './people';

/** A grade's rate: a percent with two decimals, e.g. "12.50", from a date on (null: from the
 *  beginning of time), through a to-date (null: no end). */
export interface Rate {
  grade: Grade;
  pct: string;
  /** YYYY-MM-DD, or null for a rate that applies from the beginning of time. */
  from: string | null;
  /** YYYY-MM-DD, the last date it applies on, or null for no end. */
  to: string | null;
  /** The sheet it is set on: 0 for this sheet, 1 for its parent, 2 for the parent's parent, and so on. */
  level: number;
  /** How many versions it has: 1 when first set, one more each time its grade and from-date are set
   *  again. The newest is the one shown, and in force. */
  version: number;
  /** For a forward-only version (saved with a from-date on or after the sheet's today): the highest
   *  claim added-order when it was saved — it applies only to claims added after it (Claim.added).
   *  Null: it applies to every claim. */
  after: number | null;
  /** Its older versions, newest first: a claim this version does not apply to takes the newest of
   *  them that does (none: as if this grade had no rate from this from-date). */
  earlier: { pct: string; to: string | null; after: number | null }[];
}

/** Every rate on a sheet, by grade then from-date (the one with none first), then those of its
 *  parent sheet and up (see Rate.level), each sheet's in the same order. */
export type Rates = Rate[];

/** A YYYY-MM-DD date. */
export const DATE = /^\d{4}-\d{2}-\d{2}$/;

/** A percent of 0.00 or more with up to two decimals. */
export const PCT = /^\d{1,5}(\.\d{1,2})?$/;

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/rates`;
}

/** Every rate on a sheet. */
export function listRates(sheet: string): Promise<Rates> {
  return getJson<Rate[]>(base(sheet));
}

/** Set a grade's rate from a date (null: from the beginning of time) through a to-date (null: no
 *  end), replacing the one that grade and from-date had; answers every rate as it now is. */
export function setRate(sheet: string, grade: Grade, pct: string, from: string | null, to: string | null): Promise<Rates> {
  return postJson<Rate[]>(base(sheet), { grade, pct, from, to });
}

/** Withdraw the newest version of a grade's rate for a from-date (null: from the start); the
 *  version before it applies again, or with none the rate is gone. Only a steward may. Answers
 *  every rate as it now is. */
export function withdrawRate(sheet: string, grade: Grade, from: string | null): Promise<Rates> {
  return postJson<Rate[]>(`${base(sheet)}/withdraw`, { grade, from });
}

/** How a rate import went: how many rates it set, and every rate as it now is. */
export interface ImportedRates {
  set: number;
  rates: Rates;
}

/** Set rates from pasted lines of grade,rate,from,to, each as the form would; all or nothing. */
export function importRates(sheet: string, text: string): Promise<ImportedRates> {
  return postJson<ImportedRates>(`/api/sheets/${encodeURIComponent(sheet)}/import-rates`, { text });
}

/** The grade's rate percent in force on a date: the one with the latest from-date on or before it,
 *  a rate with no from-date applying from the beginning of time; undefined when none applies, or
 *  when that rate's to-date is before the date. The sheet's own rates are looked at first; when none
 *  of them is in force on the date, its parent's, then its parent's parent's, and so on. */
export function rateOn(rates: Rates, grade: Grade, date: string): string | undefined {
  const deepest = rates.reduce((max, r) => Math.max(max, r.level ?? 0), 0);
  for (let level = 0; level <= deepest; level++) {
    const pct = levelRateOn(rates, grade, date, level);
    if (pct !== undefined) return pct;
  }
  return undefined;
}

/** The grade's rate percent in force on a date among the rates set on one level's sheet (see rateOn). */
function levelRateOn(rates: Rates, grade: Grade, date: string, level: number): string | undefined {
  let best: Rate | undefined;
  for (const r of rates) {
    if ((r.level ?? 0) !== level || r.grade !== grade || (r.from !== null && r.from > date)) continue;
    if (best === undefined || (best.from ?? '') < (r.from ?? '')) best = r;
  }
  if (best?.to != null && best.to < date) return undefined;
  return best?.pct;
}

/** The rates that apply to a claim with the added-order given: each grade and from-date's newest
 *  version that applies to it (see Rate.after), those with none left out. The rate in force (as
 *  listed, previewed and shown) is the newest version regardless; only a claim's figure uses these. */
export function ratesForClaim(rates: Rates, added: number): Rates {
  const out: Rates = [];
  for (const r of rates) {
    if (r.after === null || added > r.after) {
      out.push(r);
      continue;
    }
    const v = (r.earlier ?? []).find((e) => e.after === null || added > e.after);
    if (v !== undefined) out.push({ ...r, pct: v.pct, to: v.to, after: v.after });
  }
  return out;
}

/** How a figure rounds to the cent: half up, or half to even. */
export type Rounding = 'half-up' | 'half-even';

/** An amount in cents times a rate, divided by 100, in cents rounded as given (half to even by
 *  default); null with no rate. */
export function dueCents(amountCents: number, pct: string | undefined, rounding: Rounding = 'half-even'): number | null {
  if (pct === undefined) return null;
  // cents × hundredths of a percent = 1/10000 of a cent; BigInt keeps it exact.
  // Rounded on the size, then signed, so a negative amount rounds as a positive one does.
  const signed = BigInt(amountCents) * BigInt(cents(pct));
  const scaled = signed < 0n ? -signed : signed;
  const q = scaled / 10000n;
  const r = scaled % 10000n;
  const up = r > 5000n || (r === 5000n && (rounding === 'half-up' || q % 2n === 1n));
  const rounded = Number(up ? q + 1n : q);
  return signed < 0n ? -rounded : rounded;
}

/** Cents shown with two decimals, or n/a for none. */
export function dueText(c: number | null): string {
  return c === null ? 'n/a' : money(c);
}

/** A dated setting's values (two decimals), each from a date on until the next later from-date,
 *  earliest first. */
export interface DatedValue {
  /** YYYY-MM-DD. */
  from: string;
  value: string;
}

/** The value in force on a date: that of the latest from-date on or before it, and before every
 *  from-date the starting value. */
export function valueOn(dated: DatedValue[], date: string, start: string): string {
  let best: DatedValue | undefined;
  for (const d of dated) {
    if (d.from <= date && (best === undefined || d.from > best.from)) best = d;
  }
  return best === undefined ? start : best.value;
}

/** The floor's starting value, in force before every from-date. */
export const START_FLOOR = '1.00';

/** The late percent's starting value, in force before every from-date. */
export const START_LATE_PCT = '0.00';

/** What a claim's live figures are worked out from: the sheet's today, its late
 *  percents (each 30-day boundary past a due-by takes the one in force on it) and its policy date ('' for none: the
 *  sheet's today). */
export interface Late {
  today: string;
  pct: DatedValue[];
  policyDate: string;
  /** The rounding modes by from-date ('' for none); a claim whose date has one in force rounds by it. */
  rounding: DatedValue[];
}

/** How a claim's live figures round: by the sheet's rounding mode in force on its date when it has
 *  one; else half up when it is dated before the policy date, half to
 *  even on or after it. A correction goes by the date of the claim it corrects. */
export function rounding(c: Claim, late: Late): Rounding {
  const date = c.correctsDate ?? c.date;
  const mode = valueOn(late.rounding, date, '');
  if (mode === 'half-up' || mode === 'half-even') return mode;
  const policy = late.policyDate || late.today;
  return date < policy ? 'half-up' : 'half-even';
}

/** A claim's late charge in cents on its figure: for each full 30 days it is overdue, the late
 *  percent in force on that boundary date (its due-by plus its grace plus 30, 60, 90 ... days) of the figure plus
 *  the charges of the boundaries before it (it compounds), each rounded by the policy date (see rounding), added up; 0 when it is not overdue or is a correction. */
export function lateCents(c: Claim, figureCents: number, late: Late): number {
  if (correction(c) || !overdue(c, late.today)) return 0;
  const due = Date.parse(`${lateFrom(c)}T00:00:00Z`);
  const days = Math.round((Date.parse(`${late.today}T00:00:00Z`) - due) / 86_400_000);
  const periods = Math.floor(days / 30);
  const mode = rounding(c, late);
  let total = 0;
  for (let k = 1; k <= periods; k++) {
    const boundary = new Date(due + k * 30 * 86_400_000).toISOString().slice(0, 10);
    total += dueCents(figureCents + total, valueOn(late.pct, boundary, START_LATE_PCT), mode) ?? 0;
  }
  return total;
}

/** The rate percent in force on a date for the grade a person has in force on that date. */
export function personRateOn(rates: Rates, grades: GradeFrom[], date: string): string | undefined {
  const grade = gradeOn(grades, date);
  return grade === undefined ? undefined : rateOn(rates, grade, date);
}

/** A claim's figure in cents: the figure fixed when it was settled, or else the figure its person's
 *  last statement bound it to (OPEN or PENDING alike), or else (live) its rate figure: its
 *  amount times the rate in force on its date (among those that apply to it, see ratesForClaim) of the grade its person has in force on its date (no floor:
 *  the floor is applied before the late charge, see claimDueCents); null when it has none. */
export function claimFigureCents(c: Claim, rates: Rates, grades: GradeFrom[], late: Late): number | null {
  if (c.settledDue !== null) return cents(c.settledDue);
  if (c.stated) return c.statedDue === null ? null : cents(c.statedDue);
  return dueCents(cents(c.amount), personRateOn(ratesForClaim(rates, c.added), grades, c.date), rounding(c, late));
}

/** A claim's due in cents: a settled claim's frozen figure; else its floored figure (the greater of
 *  the sheet's floor in force on its date and its figure) with the late charge worked out on that
 *  floored figure on top. A claim bound by a statement shows
 *  the due it was bound to as is (floor and late charge included: it no longer follows the sheet's
 *  today). A correction has no floor and no charge. Null when it
 *  has no figure. */
export function claimDueCents(c: Claim, rates: Rates, grades: GradeFrom[], floor: DatedValue[], late: Late): number | null {
  const figure = claimFigureCents(c, rates, grades, late);
  if (figure === null || c.settledDue !== null || c.stated) return figure;
  const floored = correction(c) ? figure : Math.max(figure, cents(valueOn(floor, c.date, START_FLOOR)));
  return floored + lateCents(c, floored, late);
}

/** A person's due-total in cents: the sum of the due figures of their claims that count (0 with
 *  none). Null (n/a) when their grade in force on `today` has no rate on it, unless a counting claim has a
 *  figure (settled, stated, or live from the grade in force on its own date): then it is the sum of
 *  the figures there are. */
export function personDueCents(claims: Claim[], rates: Rates, grades: GradeFrom[], floor: DatedValue[], late: Late): number | null {
  const today = late.today;
  let sum = 0;
  let figured = false;
  for (const c of claims) {
    if (!counts(c)) continue;
    const due = claimDueCents(c, rates, grades, floor, late);
    if (due !== null) figured = true;
    sum += due ?? 0;
  }
  if (!figured && personRateOn(rates, grades, today) === undefined) return null;
  return sum;
}

/** A holder's part of a due in cents: the due times the share (a percent, two decimals) divided by
 *  100, rounded half to even. */
export function sharePartCents(dueCents: number, share: string): number {
  const hundredths = Math.round(Number(share) * 100);
  const n = dueCents * hundredths; // over 10_000
  const q = Math.floor(n / 10_000);
  const r = n - q * 10_000;
  if (r > 5_000) return q + 1;
  if (r < 5_000) return q;
  return q % 2 === 0 ? q : q + 1;
}

/** The rate percent of a holder's own grade in force on a claim's date, among the rates that apply
 *  to the claim (see ratesForClaim); undefined when none. */
export function holderRateOn(c: Claim, rates: Rates, holderGrades: GradeFrom[]): string | undefined {
  return personRateOn(ratesForClaim(rates, c.added), holderGrades, c.date);
}

/** A holder's part of an unsettled shared claim in cents: the claim's amount times the share divided
 *  by 100, times the holder's rate divided by 100, rounded as the claim's figure rounds (see
 *  rounding); 0 when the holder's grade has no rate. */
export function holderPartCents(c: Claim, share: string, pct: string | undefined, late: Late): number {
  if (pct === undefined) return 0;
  // cents × hundredths × hundredths = 1/10^8 of a cent; BigInt keeps it exact.
  const signed = BigInt(cents(c.amount)) * BigInt(cents(share)) * BigInt(cents(pct));
  const scaled = signed < 0n ? -signed : signed;
  const q = scaled / 100_000_000n;
  const r = scaled % 100_000_000n;
  const up = r > 50_000_000n || (r === 50_000_000n && (rounding(c, late) === 'half-up' || q % 2n === 1n));
  const rounded = Number(up ? q + 1n : q);
  return signed < 0n ? -rounded : rounded;
}

/** What shared claims move, per person id: the due (cents) and its settled and open parts, and how
 *  many parts they hold. Of each claim that counts for its own person (`claims`: their claims that
 *  count, as liveClaims) and has a due, each holder gains their part (see holderPartCents; a SETTLED
 *  claim keeps its frozen parts, see sharePartCents) and the claim's own person loses it. A part from a
 *  grade with no rate is not held. */
export interface ShareParts {
  due: number;
  settled: number;
  open: number;
  held: number;
}
export function sharePartsCents(people: { id: number; grades: GradeFrom[]; claims: Claim[] }[], rates: Rates,
  floor: DatedValue[], late: Late): Map<number, ShareParts> {
  const out = new Map<number, ShareParts>();
  const gradesOf = new Map(people.map((p) => [p.id, p.grades]));
  const at = (id: number) => {
    let x = out.get(id);
    if (!x) out.set(id, (x = { due: 0, settled: 0, open: 0, held: 0 }));
    return x;
  };
  for (const p of people) {
    for (const c of p.claims) {
      if (!c.shares?.length || !counts(c)) continue;
      const due = claimDueCents(c, rates, p.grades, floor, late);
      if (due === null) continue;
      for (const s of c.shares) {
        let part: number;
        let rated = true;
        if (c.status === 'SETTLED') {
          part = sharePartCents(due, s.share);
        } else {
          const pct = holderRateOn(c, rates, gradesOf.get(s.personId) ?? []);
          rated = pct !== undefined;
          part = holderPartCents(c, s.share, pct, late);
        }
        const holder = at(s.personId);
        const own = at(p.id);
        holder.due += part;
        own.due -= part;
        if (rated) holder.held += 1;
        if (c.status === 'SETTLED') {
          holder.settled += part;
          own.settled -= part;
        } else {
          holder.open += part;
          own.open -= part;
        }
      }
    }
  }
  return out;
}

/** The due figures in cents of the claims that count (see personDueCents), split by status: SETTLED
 *  claims at their frozen figures (corrections included), and open (OPEN, PENDING) claims. A claim
 *  with no figure adds nothing; the two add up to the person's due-total before the cap. */
export function settledOpenCents(claims: Claim[], rates: Rates, grades: GradeFrom[], floor: DatedValue[],
  late: Late): { settled: number; open: number } {
  const out = { settled: 0, open: 0 };
  for (const c of claims) {
    if (!counts(c)) continue;
    const due = claimDueCents(c, rates, grades, floor, late) ?? 0;
    if (c.status === 'SETTLED') out.settled += due;
    else out.open += due;
  }
  return out;
}

/** The settled figures that count toward a person's score, in cents: the due figures of the SETTLED
 *  claims that count and correct nothing (a correction is left out). */
export function scoreSettledCents(claims: Claim[], rates: Rates, grades: GradeFrom[], floor: DatedValue[],
  late: Late): number {
  return settledOpenCents(claims.filter((c) => !c.corrects), rates, grades, floor, late).settled;
}

/** The overdue claims among those that count: how many, and the sum of their due figures in cents
 *  (a claim with no figure adds nothing). */
export function overdueCents(claims: Claim[], rates: Rates, grades: GradeFrom[], floor: DatedValue[],
  late: Late): { count: number; total: number } {
  let count = 0;
  let total = 0;
  for (const c of claims) {
    if (!overdue(c, late.today)) continue;
    count += 1;
    total += claimDueCents(c, rates, grades, floor, late) ?? 0;
  }
  return { count, total };
}

/** The due figures in cents of the OPEN and PENDING claims among those that count, split by the
 *  claim's age on the sheet's today (days from its date): 0 to 30, 31 to 60, and 61 or more. A
 *  claim dated after today is 0 to 30; a claim with no figure adds nothing. */
export function agedCents(claims: Claim[], rates: Rates, grades: GradeFrom[], floor: DatedValue[],
  late: Late): { upTo30: number; upTo60: number; over60: number } {
  const today = Date.parse(late.today + 'T00:00:00Z');
  const out = { upTo30: 0, upTo60: 0, over60: 0 };
  for (const c of claims) {
    if (!isOpen(c)) continue;
    const due = claimDueCents(c, rates, grades, floor, late) ?? 0;
    const age = Math.round((today - Date.parse(c.date + 'T00:00:00Z')) / 86_400_000);
    if (age <= 30) out.upTo30 += due;
    else if (age <= 60) out.upTo60 += due;
    else out.over60 += due;
  }
  return out;
}

/** A preview of a candidate rate for a grade, saving nothing: of the OPEN and PENDING claims of
 *  the people given whose grade in force on the claim's date is that grade, how many would show a
 *  different due if that rate applied to the grade on every date, and the sum of the differences
 *  in cents (new due minus current due; a due of n/a counts as 0). A claim bound by a statement
 *  keeps its figure, so it does not change; a settled claim is not counted. */
export function ratePreviewCents(people: { grades: GradeFrom[]; claims: Claim[] }[], rates: Rates, grade: Grade,
  pct: string, floor: DatedValue[], late: Late): { count: number; diff: number } {
  const candidate: Rates = [...rates.filter((r) => r.grade !== grade), { grade, pct, from: null, to: null, level: 0, version: 1, after: null, earlier: [] }];
  let count = 0;
  let diff = 0;
  for (const p of people) {
    for (const c of p.claims) {
      if (!isOpen(c) || gradeOn(p.grades, c.date) !== grade) continue;
      const now = claimDueCents(c, rates, p.grades, floor, late);
      const then = claimDueCents(c, candidate, p.grades, floor, late);
      if (now === then) continue;
      count += 1;
      diff += (then ?? 0) - (now ?? 0);
    }
  }
  return { count, diff };
}

/** A person's score: their settled figures (cents, see settledOpenCents) divided by 100, minus 5 for
 *  every overdue claim that counts, rounded half to even to a whole number. Worked in whole
 *  hundredths of a cent so no rounding error creeps in. */
export function scoreOf(settledCents: number, overdueCount: number): number {
  const n = settledCents - 50_000 * overdueCount; // the score in 1/10000ths
  const q = Math.floor(n / 10_000);
  const r = n - q * 10_000;
  if (r > 5_000 || (r === 5_000 && q % 2 !== 0)) return q + 1;
  return q;
}
