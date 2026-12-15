// The active sheet's rates for each grade, a percent with two decimals, each from a date (or, with
// no from-date, from the beginning of time). Re-read from the store whenever a sheet is loaded. A
// claim's due is its amount times its grade's rate in force on the claim's date (the latest
// from-date on or before it, through its to-date when it has one), divided by 100, rounded to two decimals by the sheet's policy date (half
// up for a claim dated before it, half to even on or after; a correction rounds by the date of the
// claim it corrects); with no rate in force on that date its due is n/a (null here).
// A sheet may name a parent (the parent setting): a grade with no rate in force on a date on this sheet
// takes the parent's rate for that grade and date, then the parent's parent, up to three levels up
// and, for a sheet that was cloned, then the rate of the sheet it was cloned from (and so on up that
// sheet's parents and source) (`inherited`, nearest first, re-read with the sheet and whenever the
// parent setting is saved).
// A rate saved with a from-date on or after the sheet's today is forward-only: it applies only to
// claims added after it was saved (a claim's `added` greater than the rate's `after`); a claim
// added before it uses the newest older version of that grade and from-date that applies to it (or,
// with none, none from that from-date). The rates panel, the preview and the calendar show the rate in
// force (`rateOn` with no claim) without regard to this.
import { getJson, postJson, putJson } from './api/http';
import { claims, cents, lateFrom, money, overdue, sharePartCents, type Claim } from './claims.svelte';
import { gradeOn, people, type Grade, type GradeFrom } from './people.svelte';
import { floorCents, latePctHundredths, roundsHalfUp } from './settings.svelte';
import { shownToday } from './session.svelte';

/** `from` is yyyy-mm-dd, or null for a rate that applies from the beginning of time; `to` is
 *  yyyy-mm-dd (the last day it applies), or null for a rate with no end. A rate is kept as versions:
 *  setting it again for the same grade and from-date keeps the old value as an older version; this is
 *  the newest (the one in force), and `version` counts its versions. */
export type Rate = { grade: Grade; rate: string; from: string | null; to: string | null; version: number;
  /** For a forward-only version, the sequence number it was saved after: it applies only to claims
   *  whose `added` is greater. Null for one that applies to every claim. */
  after: number | null;
  /** The older versions it replaced, newest first. */
  older: RateVersion[] };

/** An older version of a rate (the grade and from-date are its rate's). */
export type RateVersion = { version: number; rate: string; to: string | null; after: number | null };

export const rates = $state<{ sheet: string | null; list: Rate[]; inherited: Rate[][] }>({ sheet: null, list: [], inherited: [] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/rates`;
}

/** A rate as entered: a percent 0.00 or more, with up to two decimals. */
export function validRate(text: string): boolean {
  return /^\d{1,5}(\.\d{1,2})?$/.test(text.trim());
}

/** A grade's rates, undated first, then by from-date. */
export function ratesOf(grade: Grade): Rate[] {
  return rates.list
    .filter((r) => r.grade === grade)
    .sort((a, b) => (a.from ?? '').localeCompare(b.from ?? ''));
}

/** The grade's rate in force on a date (yyyy-mm-dd): the latest from-date on or before it, unless its
 *  to-date is before the date; null with none. Given the `added` of a claim, the rate that applies
 *  to that claim (leaving out forward-only versions saved after it was added). */
export function rateOn(grade: Grade, date: string, added: number | null = null): string | null {
  for (const level of [rates.list, ...rates.inherited]) {
    const rate = levelRateOn(added === null ? level : applying(level, added), grade, date);
    if (rate !== null) return rate;
  }
  return null;
}

/** Whether a rate version applies to a claim with that `added`. */
function appliesTo(v: { after: number | null }, added: number): boolean {
  return v.after === null || added > v.after;
}

/** One sheet's rates as they apply to a claim with that `added`: for each grade and from-date, the
 *  newest version that applies to it. */
function applying(list: Rate[], added: number): Rate[] {
  const out: Rate[] = [];
  for (const r of list) {
    if (appliesTo(r, added)) {
      out.push(r);
      continue;
    }
    const v = r.older.find((o) => appliesTo(o, added));
    if (v !== undefined) out.push({ ...r, rate: v.rate, to: v.to, version: v.version, after: v.after });
  }
  return out;
}

/** The grade's rate in force on a date in one sheet's rates; null with none (or one that ended). */
function levelRateOn(list: Rate[], grade: Grade, date: string): string | null {
  let found: Rate | null = null;
  for (const r of list) {
    if (r.grade !== grade || (r.from !== null && r.from > date)) continue;
    if (found === null || (r.from !== null && (found.from === null || r.from > found.from))) found = r;
  }
  if (found?.to != null && found.to < date) return null; // it ended before the date
  return found?.rate ?? null;
}

/** A candidate rate taken to apply to a grade on every date (for a preview; nothing is saved). */
export type RateOverride = { grade: Grade; rate: string };

/** Cents times a grade's rate in force on a date, divided by 100, rounded to whole cents (half up
 *  when halfUp, otherwise half to even); null with no rate. */
export function dueCents(amountCents: number, grade: Grade, date: string, halfUp = false,
  override: RateOverride | null = null, added: number | null = null): number | null {
  const rate = override !== null && override.grade === grade ? override.rate : rateOn(grade, date, added);
  if (rate === null) return null;
  return round(BigInt(amountCents) * BigInt(cents(rate)), halfUp); // cents x hundredths of a percent
}

/** A product in ten-thousandths of a cent, rounded to whole cents, half up (away from zero) or half
 *  to even (symmetric about zero). */
function round(product: bigint, halfUp: boolean, unit = 10000n): number {
  const negative = product < 0n;
  const p = negative ? -product : product;
  let q = p / unit;
  const r = p % unit;
  const half = unit / 2n;
  if (r > half || (r === half && (halfUp || q % 2n === 1n))) q += 1n;
  return Number(negative ? -q : q);
}

/**
 * A claim's due in cents split among its own person and its holders. Each holder's part is the
 * claim's amount times their share / 100 times the rate of the holder's own grade in force on the
 * claim's date / 100, rounded like the claim; a holder whose grade has no rate takes no part. A
 * SETTLED claim keeps its parts frozen: its frozen due times the share / 100, rounded half to even.
 * The own person (first) takes the due less the holders' parts.
 */
export function sharedParts(c: Claim, dueCents: number): { personId: number; cents: number }[] {
  const frozen = c.status === 'SETTLED' && c.settledDue !== null;
  const holders: { personId: number; cents: number }[] = [];
  for (const s of c.shares) {
    if (frozen) {
      holders.push({ personId: s.personId, cents: sharePartCents(dueCents, s.share) });
      continue;
    }
    const holder = people.list.find((x) => x.id === s.personId);
    const grade = holder === undefined ? null : gradeOn(holder.grades, c.date);
    const rate = grade === null ? null : rateOn(grade, c.date, c.added);
    if (rate === null) continue;
    // cents x hundredths of a percent x hundredths of a percent
    const product = BigInt(cents(c.amount)) * BigInt(cents(s.share)) * BigInt(cents(rate));
    const halfUp = roundsHalfUp(roundDate(c));
    holders.push({ personId: s.personId, cents: round(product, halfUp, 100_000_000n) });
  }
  const own = dueCents - holders.reduce((a, h) => a + h.cents, 0);
  return [{ personId: c.personId, cents: own }, ...holders];
}

/** The date a claim rounds by: for a correction, the date of the claim it corrects; otherwise its own. */
export function roundDate(c: Claim): string {
  if (c.corrects === null) return c.date;
  const corrected = claims.list.find((k) => k.personId === c.personId && k.number === c.corrects);
  return corrected?.date ?? c.date;
}

/** Whole days from one yyyy-mm-dd date to a later one. */
function daysBetween(from: string, to: string): number {
  return Math.round((Date.parse(`${to}T00:00:00Z`) - Date.parse(`${from}T00:00:00Z`)) / 86_400_000);
}

/** A yyyy-mm-dd date plus a number of days. */
export function addDays(date: string, days: number): string {
  return new Date(Date.parse(`${date}T00:00:00Z`) + days * 86_400_000).toISOString().slice(0, 10);
}

/**
 * An overdue claim's late charge on its figure: for every full 30 days it is overdue (past its due-by,
 * up to the sheet's today), the late percent in force on that boundary date (due-by plus 30, 60, 90 ...
 * days) of the figure plus the charges of the boundaries before it (compounding), each rounded to cents by the claim's date against the policy date, added up.
 * Never bound by a statement; 0 for a claim that is not overdue, or whose late charge a steward waived.
 */
export function lateCents(c: Claim, figureCents: number): number {
  if (c.waived || !overdue(c) || shownToday() === null || figureCents < 0) return 0; // a correction has no late charge
  const due = lateFrom(c); // the due-by plus its grade's grace
  const periods = Math.floor(daysBetween(due, shownToday()) / 30);
  let total = 0;
  for (let n = 1; n <= periods; n++) {
    const pct = latePctHundredths(addDays(due, 30 * n));
    if (pct !== 0) total += round(BigInt(figureCents + total) * BigInt(pct), roundsHalfUp(c.date));
  }
  return total;
}

/**
 * A claim's due: the figure fixed when it was settled (its late charge frozen in), otherwise the
 * figure as shown that its person's last statement bound it to (its late charge in it, no longer
 * following the sheet's today; n/a when it bound n/a), otherwise live at the rate in force on the
 * claim's date of the person's grade in force on that date (a claim settled with no rate stays n/a);
 * it is raised to the floor in force on the claim's date, and an overdue claim's late charge on that
 * floored figure goes on top (the floor applies first). A live due of n/a stays n/a. A
 * correction (a negative amount) has no floor and no late charge.
 */
export function claimDueCents(c: Claim, grades: GradeFrom[], override: RateOverride | null = null): number | null {
  // a SETTLED claim keeps the figure frozen when it was settled; one settled with no figure (n/a) stays live
  if (c.settledDue !== null) return cents(c.settledDue);
  // a claim a statement bound shows the figure bound, its late charge (and the floor) included
  if (c.statedDue !== null) return cents(c.statedDue);
  let figure: number | null;
  if (c.stated && c.statedNa) figure = null; // bound to n/a
  else {
    const grade = gradeOn(grades, c.date);
    figure = grade === null ? null : dueCents(cents(c.amount), grade, c.date, roundsHalfUp(roundDate(c)), override, c.added);
  }
  if (figure === null) return null;
  // the floor in force on the claim's date first (not a correction), then the late charge on that floored figure
  const floored = cents(c.amount) < 0 ? figure : Math.max(figure, floorCents(c.date));
  return floored + lateCents(c, floored);
}

/**
 * A preview of a candidate rate for a grade on every date: of the OPEN and PENDING claims whose
 * person has that grade on the claim's date, how many would show a different due, and the sum of
 * new due minus current due in cents (n/a counts as 0). A claim bound by a statement keeps its figure.
 */
export function previewRate(grade: Grade, rate: string): { count: number; diffCents: number } {
  const override: RateOverride = { grade, rate };
  let count = 0;
  let diffCents = 0;
  for (const c of claims.list) {
    if (c.status !== 'OPEN' && c.status !== 'PENDING') continue;
    const p = people.list.find((x) => x.id === c.personId);
    if (p === undefined || gradeOn(p.grades, c.date) !== grade) continue;
    const now = claimDueCents(c, p.grades);
    const next = claimDueCents(c, p.grades, override);
    if (now === next) continue;
    count++;
    diffCents += (next ?? 0) - (now ?? 0);
  }
  return { count, diffCents };
}

/** Due cents as shown: two decimals, or n/a. */
export function dueText(c: number | null): string {
  return c === null ? 'n/a' : money(c);
}

export async function loadRates(sheet: string): Promise<void> {
  rates.sheet = sheet;
  rates.list = [];
  rates.inherited = [];
  const [list, inherited] = await Promise.all([getJson<Rate[]>(base(sheet)), getJson<Rate[][]>(`${base(sheet)}/inherited`)]);
  if (rates.sheet === sheet) {
    rates.list = list;
    rates.inherited = inherited;
  }
}

/** Re-reads the ancestors' rates (after the parent setting changes). */
export async function loadInherited(sheet: string): Promise<void> {
  const inherited = await getJson<Rate[][]>(`${base(sheet)}/inherited`);
  if (rates.sheet === sheet) rates.inherited = inherited;
}

/** Sets a grade's rate from a date (blank: from the beginning of time) through a date (blank: no
 *  end), as the newest version of the one with that from-date. */
export async function setRate(sheet: string, grade: Grade, rate: string, from: string, to: string): Promise<void> {
  const r = await putJson<Rate>(base(sheet), { grade, rate, from, to });
  if (rates.sheet !== sheet) return;
  const i = rates.list.findIndex((x) => x.grade === r.grade && x.from === r.from);
  if (i >= 0) rates.list[i] = r;
  else rates.list.push(r);
}

/** Sets every pasted line of grade,rate,from,to in order (all or none); how many were set. */
/** Withdraws the newest version of a grade's rate for a from-date (null: from the start), as only a
 *  steward may: the version before it applies again, or, with none, the rate is gone. */
export async function withdrawRate(sheet: string, grade: Grade, from: string | null): Promise<void> {
  const r = await postJson<{ rate: Rate | null }>(`${base(sheet)}/withdraw`, { grade, from: from ?? '' });
  if (rates.sheet !== sheet) return;
  const i = rates.list.findIndex((x) => x.grade === grade && x.from === from);
  if (r.rate === null) {
    if (i >= 0) rates.list.splice(i, 1);
  } else if (i >= 0) rates.list[i] = r.rate;
  else rates.list.push(r.rate);
}

export async function importRates(sheet: string, text: string): Promise<number> {
  const r = await postJson<{ set: number; rates: Rate[] }>(`${base(sheet)}/import`, { text });
  if (rates.sheet === sheet) {
    for (const x of r.rates) {
      const i = rates.list.findIndex((y) => y.grade === x.grade && y.from === x.from);
      if (i >= 0) rates.list[i] = x;
      else rates.list.push(x);
    }
  }
  return r.set;
}
