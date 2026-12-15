// The active sheet's rates: a percent with two decimals, travelling as text, with an optional
// from-date (YYYY-MM-DD; null means from the beginning of time). A grade may have several rates;
// on a date, the one in force is the one whose from-date is the latest on or before it. A rate may
// carry a to-date (null: no end) and applies through it; past it, with no later rate, there is none.
import { getJson, postJson } from './api/http';
import { session, shownToday } from './session.svelte';
import { people, type Grade, type GradeFrom } from './people.svelte';
import { cents, claims, counts, isDeferred, isOpen, type Claim } from './claims.svelte';
import { settings, floorOn, latePctOn, graceOn, roundingOn } from './settings.svelte';

/** `version` counts the rate's versions for its grade and from-date (the newest, in force, is the rate shown);
 *  an inherited rate carries none. `forward` is, for a forward-only rate (saved with a from-date on or after the
 *  sheet's today), the highest claim id when it was saved: it applies only to claims with a greater id (null or
 *  absent: to every claim). `prior` holds the versions it replaced, oldest first, which a claim the newer ones do
 *  not apply to still uses. */
export type Rate = { grade: Grade; pct: string; from: string | null; to: string | null; version?: number | null;
  forward?: number | null; prior?: Rate[] | null };

/** `list` is ordered by grade, then from-date (the one with none first). `inherited` holds the rates of the
 *  sheet's parent, its parent's parent and the one above (nearest first), each ordered as `list`. */
export const rates = $state<{ sheet: string | null; list: Rate[]; inherited: Rate[][] }>({
  sheet: null,
  list: [],
  inherited: [],
});

/** A rate the form accepts: 0.00 or more, up to two decimals. */
export const PCT = /^\d{1,5}(\.\d{1,2})?$/;

/** A from-date the form accepts (or blank, for no from-date). */
export const DATE = /^\d{4}-\d{2}-\d{2}$/;

/** Shown in place of a due that has no rate to work from. */
export const NA = 'n/a';

/** A two-decimal number as text, in hundredths (so arithmetic is exact). */
function hundredths(text: string): number {
  const [whole, frac = ''] = text.split('.');
  return Number(whole) * 100 + Number(frac.padEnd(2, '0'));
}

function byGradeAndFrom(a: Rate, b: Rate): number {
  if (a.grade !== b.grade) return a.grade < b.grade ? -1 : 1;
  return (a.from ?? '').localeCompare(b.from ?? '');
}

/** The grade in force on `date` (YYYY-MM-DD): the one whose from-date is the latest on or before
 *  it, else the first grade (from the beginning of time). */
export function gradeOn(grades: GradeFrom[], date: string | null): Grade {
  let grade = grades[0]?.grade ?? 'A';
  for (const g of grades) {
    if (g.from === null || (date !== null && g.from <= date)) grade = g.grade;
  }
  return grade;
}

/** How the screen shows a person's name: `<name> (<grade in force on the sheet's today>)`. Exports, audit
 *  lines, the import and paste boxes and name selects use the plain name instead. */
export function shownName(p: { name: string; grades: GradeFrom[] }): string {
  return `${p.name} (${gradeOn(p.grades, shownToday())})`;
}

/** `grade`'s rate in force on `date` (YYYY-MM-DD): the sheet's own, else its parent's, then the parent's
 *  parent, up to three levels up, then (for a clone) its source's and so on up its lineage; undefined when none applies. With `claimId`, the rate that claim uses: a
 *  forward-only rate saved after the claim was added is left out (for it, the version before it, if any, stands). */
export function rateOn(grade: Grade, date: string | null, claimId: number | null = null): string | undefined {
  for (const list of [rates.list, ...rates.inherited]) {
    const pct = rateIn(list, grade, date, claimId);
    if (pct !== undefined) return pct;
  }
  return undefined;
}

/** Whether rate version `r` applies to claim `claimId` (null: any rate in force applies). */
function appliesTo(r: Rate, claimId: number | null): boolean {
  return r.forward == null || claimId === null || claimId > r.forward;
}

/** `grade`'s rate in force on `date` among the rates of one sheet (for `claimId`, see {@link rateOn}); undefined when none applies. */
function rateIn(list: Rate[], grade: Grade, date: string | null, claimId: number | null): string | undefined {
  let found: Rate | undefined;
  for (const r of list) {
    if (r.grade !== grade || !(r.from === null || (date !== null && r.from <= date))) continue;
    // the newest version that applies to the claim
    for (const v of [...(r.prior ?? []), r]) {
      if (appliesTo(v, claimId)) found = v;
    }
  }
  if (found === undefined || (found.to !== null && date !== null && found.to < date)) return undefined;
  return found.pct;
}

/** How a claim's live figures round: half up (away from zero) or half to even. */
export type Rounding = 'half-up' | 'half-even';

/**
 * A claim's rounding: the rounding mode in force on the date it rounds by, when one is; otherwise half up when the date it rounds by — its own, or for a correction the date of the
 * claim it corrects — is before the sheet's policy date (blank: the sheet's today); half to even otherwise.
 */
export function roundingOf(c: Claim): Rounding {
  let date = c.date;
  if (c.corrects !== null) {
    const corrected = claims.list.find((o) => o.personId === c.personId && o.number === c.corrects);
    if (corrected) date = corrected.date;
  }
  const set = roundingOn(date);
  if (set !== null) return set;
  const policy = settings.policyDate !== '' ? settings.policyDate : shownToday();
  return policy !== null && date < policy ? 'half-up' : 'half-even';
}

/**
 * The rate figure on `amountCents` at `grade`'s rate in force on `date`, in cents: amount × rate / 100,
 * rounded to two decimals by `rounding` — before the floor and the late charge (see {@link claimDueCents});
 * null when no rate applies.
 */
export function dueCents(amountCents: number, grade: Grade, date: string | null, rounding: Rounding = 'half-even',
  claimId: number | null = null): number | null {
  const pct = rateOn(grade, date, claimId);
  if (pct === undefined) return null;
  // cents × hundredths-of-a-percent / 10000 = cents; all integers stay well within 2^53.
  return rounded(amountCents * hundredths(pct), 10000, rounding);
}

/**
 * A holder's part of a live (not SETTLED) shared claim, in cents: the claim's amount times their `share` divided by
 * 100, times the rate of the holder's own grade (of `holderGrades`) in force on the claim's date divided by 100,
 * rounded like the claim; null when that grade has no rate there (the part is then 0.00).
 */
export function holderPartCents(c: Claim, holderGrades: GradeFrom[], share: string): number | null {
  const pct = rateOn(gradeOn(holderGrades, c.date), c.date, c.id);
  if (pct === undefined) return null;
  // cents × hundredths of the share × hundredths of the rate / 10^8 = cents, worked in BigInt to stay exact
  const num = BigInt(cents(c.amount)) * BigInt(hundredths(share)) * BigInt(hundredths(pct));
  const den = 100_000_000n;
  const a = num < 0n ? -num : num;
  const q = a / den;
  const r = a - q * den;
  const up = r * 2n > den || (r * 2n === den && (roundingOf(c) === 'half-up' || q % 2n === 1n));
  const m = Number(up ? q + 1n : q);
  return num < 0n ? -m : m;
}

/** `cents` raised to the sheet's floor in force on `date` when below it; a correction (a negative amount) has no floor. */
function floored(amountCents: number, cents: number, date: string | null): number {
  return amountCents < 0 ? cents : Math.max(cents, hundredths(floorOn(date)));
}

/** `num / den` (integers, `den` positive) rounded by `rounding`, symmetrically about zero. */
export function rounded(num: number, den: number, rounding: Rounding): number {
  const a = Math.abs(num);
  const q = Math.floor(a / den);
  const r = a - q * den;
  const up = r * 2 > den || (r * 2 === den && (rounding === 'half-up' || q % 2 === 1));
  const m = up ? q + 1 : q;
  return num < 0 ? -m : m;
}

/** How many full 30 days a claim is past its graced due-by on `today`; 0 when it is not past it. */
function overduePeriods(c: Claim, today: string | null): number {
  if (today === null) return 0;
  const days = Math.round((Date.parse(today) - Date.parse(gracedDueBy(c))) / 86_400_000);
  return days > 0 ? Math.floor(days / 30) : 0;
}

/**
 * The late charge on `figure` (cents) for a claim: for every full 30 days an OPEN claim is overdue on the sheet's
 * today, the late percent in force on that boundary date (its due-by plus 30, 60, 90 ... days) of its figure
 * plus the charges of the boundaries before it (compounding), rounded by the claim's rounding; the charges added up. A statement
 * never binds the charge; a settled claim has it frozen into its due.
 */
export function lateCents(c: Claim, figure: number): number {
  if (!isOpen(c) || isDeferred(c) || c.waived || figure < 0) return 0; // a correction, a deferred claim or a waived one takes no late charge
  const periods = overduePeriods(c, shownToday());
  const due = Date.parse(gracedDueBy(c));
  let total = 0;
  for (let k = 1; k <= periods; k++) {
    // each full 30 days adds the late percent in force on its boundary date, rounded like the claim
    const boundary = new Date(due + k * 30 * 86_400_000).toISOString().slice(0, 10);
    const pct = hundredths(latePctOn(boundary));
    // compounding: of the figure plus the charges of the boundaries before this one
    if (pct !== 0) total += rounded((figure + total) * pct, 10000, roundingOf(c));
  }
  return total;
}

/**
 * A claim's due in cents: the one fixed when it was settled, else the one its person's last statement bound
 * it to (its due as shown then: its floored figure plus the late charge on it), else live: the rate figure at the
 * grade in force on the claim's date (of `grades`) raised to the floor in force on its date, plus the late charge
 * worked out on that floored figure (a correction: no floor, no charge); null when it has no figure.
 */
export function claimDueCents(c: Claim, grades: GradeFrom[]): number | null {
  if (c.due !== null) return cents(c.due);
  if (c.stated) return c.statedDue === null ? null : cents(c.statedDue);
  const figure = dueCents(cents(c.amount), gradeOn(grades, c.date), c.date, roundingOf(c), c.id);
  if (figure === null) return null;
  const base = floored(cents(c.amount), figure, c.date);
  return base + lateCents(c, base);
}

/**
 * A due-total over `list` (one person's claims) in cents: the sum of the counted claims' figures.
 * n/a (null) when the grade in force on `today` has no rate on it, unless a counted claim has a figure
 * (settled, stated, or live at the grade in force on its own date) — then it is the sum of the figures there are.
 */
export function dueTotalCents(list: Claim[], grades: GradeFrom[], today: string | null, holds: Hold[] = []): number | null {
  const counted = list.filter((c) => counts(c, holds));
  const figures = counted.map((c) => claimDueCents(c, grades));
  if (rateOn(gradeOn(grades, today), today) === undefined && figures.every((f) => f === null)) return null;
  return figures.reduce<number>((sum, f) => sum + (f ?? 0), 0);
}

/** A claim's due-by (YYYY-MM-DD), fixed when it was created from its person's own terms, else their grade's, else the sheet's, on its date. */
export function dueBy(c: Claim): string {
  return c.dueBy;
}

/**
 * The date a claim's overdue and late charge count from (YYYY-MM-DD): its due-by plus the grace days of its
 * person's grade in force on its date, as in force on that date; its due-by when there are none.
 */
export function gracedDueBy(c: Claim): string {
  const person = people.list.find((p) => p.id === c.personId);
  const grace = person ? graceOn(gradeOn(person.grades, c.date), c.date) : 0;
  if (grace === 0) return dueBy(c);
  return new Date(Date.parse(dueBy(c)) + grace * 86_400_000).toISOString().slice(0, 10);
}

/** Whether a claim is overdue: it is OPEN, not deferred, and its due-by plus its grade's grace is before the sheet's `today`. */
export function isOverdue(c: Claim, today: string | null): boolean {
  return isOpen(c) && !isDeferred(c, today) && today !== null && gracedDueBy(c) < today;
}

/** A person's overdue claims that count (not an OPEN claim within one of their `holds`, unless bound): how many, and their due in cents. */
export function overdueOf(list: Claim[], grades: GradeFrom[], today: string | null, holds: Hold[] = []): { count: number; cents: number } {
  const overdue = list.filter((c) => counts(c, holds) && isOverdue(c, today));
  return { count: overdue.length, cents: overdue.reduce((sum, c) => sum + (claimDueCents(c, grades) ?? 0), 0) };
}

/** Re-read the rates of `sheet` from the store; a reply for a sheet no longer active is dropped. */
export async function loadRates(sheet: string): Promise<void> {
  if (rates.sheet !== sheet) {
    rates.sheet = sheet;
    rates.list = [];
    rates.inherited = [];
  }
  const [list, inherited] = await Promise.all([
    getJson<Rate[]>(`/api/sheets/${encodeURIComponent(sheet)}/rates`),
    getJson<Rate[][]>(`/api/sheets/${encodeURIComponent(sheet)}/rates/inherited`),
  ]);
  if (session.sheet === sheet) {
    rates.sheet = sheet;
    rates.list = list;
    rates.inherited = inherited;
  }
}

/** Set `grade`'s rate from `from` (null: from the beginning of time) through `to` (null: no end),
 *  replacing one already there. */
export async function setRate(grade: Grade, pct: string, from: string | null, to: string | null = null): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<Rate>('/api/rates', { sheet, user: session.user, grade, pct, from, to });
  if (rates.sheet !== sheet) return;
  const others = rates.list.filter((x) => !(x.grade === r.grade && x.from === r.from));
  rates.list = [...others, r].sort(byGradeAndFrom);
  // the reply does not carry whether it is forward-only, nor the versions it replaced: re-read them
  if (sheet !== null) await loadRates(sheet);
}

/** A rate preview: how many OPEN and PENDING claims at `grade` would show a different due at `pct`, and the
 *  sum of the differences (new due minus current, two decimals). */
export type RatePreview = { grade: Grade; pct: string; count: number; diff: string };

/** Preview `pct` as `grade`'s rate on every date, worked out by the store; nothing is saved. */
export function previewRate(grade: Grade, pct: string): Promise<RatePreview> {
  const sheet = session.sheet ?? '';
  const q = `grade=${encodeURIComponent(grade)}&pct=${encodeURIComponent(pct)}`;
  return getJson<RatePreview>(`/api/sheets/${encodeURIComponent(sheet)}/rates/preview?${q}`);
}

/** Import pasted lines of grade,rate[,from[,to]]: all are checked first, then all are set in order (or none);
 *  the rates are re-read from the store. Resolves to how many were set. */
export async function importRates(text: string): Promise<number> {
  const sheet = session.sheet;
  const r = await postJson<{ set: number }>('/api/rates/import', { sheet, user: session.user, text });
  if (sheet !== null) await loadRates(sheet);
  return r.set;
}

/** Withdraw `grade`'s rate from `from` (null: from the beginning of time), a steward only: its newest version is
 *  removed and the one before it, if any, applies again; with none the rate is gone. Rejects when refused; the
 *  rates are re-read from the store. */
export async function withdrawRate(grade: Grade, from: string | null): Promise<void> {
  const sheet = session.sheet;
  await postJson('/api/rates/withdraw', { sheet, user: session.user, grade, from });
  if (sheet !== null) await loadRates(sheet);
}
