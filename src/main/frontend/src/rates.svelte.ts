// The active sheet's rates: a percent with two decimals, travelling as text, with an optional
// from-date (YYYY-MM-DD; null means from the beginning of time). A grade may have several rates;
// on a date, the one in force is the one whose from-date is the latest on or before it.
import { getJson, postJson } from './api/http';
import { session } from './session.svelte';
import type { Grade, GradeFrom } from './people.svelte';
import { cents, counts, type Claim } from './claims.svelte';
import { settings } from './settings.svelte';

export type Rate = { grade: Grade; pct: string; from: string | null };

/** `list` is ordered by grade, then from-date (the one with none first). */
export const rates = $state<{ sheet: string | null; list: Rate[] }>({
  sheet: null,
  list: [],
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

/** `grade`'s rate in force on `date` (YYYY-MM-DD); undefined when none applies. */
export function rateOn(grade: Grade, date: string | null): string | undefined {
  let pct: string | undefined;
  for (const r of rates.list) {
    if (r.grade === grade && (r.from === null || (date !== null && r.from <= date))) pct = r.pct;
  }
  return pct;
}

/**
 * The due on `amountCents` at `grade`'s rate in force on `date`, in cents: amount × rate / 100,
 * rounded half to even to two decimals, raised to the sheet's floor when below it (a correction has no
 * floor); null when no rate applies.
 */
export function dueCents(amountCents: number, grade: Grade, date: string | null): number | null {
  const pct = rateOn(grade, date);
  if (pct === undefined) return null;
  // cents × hundredths-of-a-percent / 10000 = cents; all integers stay well within 2^53.
  const n = amountCents * hundredths(pct);
  const q = Math.floor(n / 10000);
  const r = n - q * 10000;
  const due = r > 5000 || (r === 5000 && Math.abs(q % 2) === 1) ? q + 1 : q;
  // A correction (a negative amount) has no floor.
  return amountCents < 0 ? due : Math.max(due, hundredths(settings.floor));
}

/** `num / den` rounded half to even (non-negative integers). */
function roundHalfEven(num: number, den: number): number {
  const q = Math.floor(num / den);
  const r = num - q * den;
  return r * 2 > den || (r * 2 === den && q % 2 === 1) ? q + 1 : q;
}

/** How many full 30 days a claim is past its due-by on `today`; 0 when it is not past it. */
function overduePeriods(c: Claim, today: string | null): number {
  if (today === null) return 0;
  const days = Math.round((Date.parse(today) - Date.parse(dueBy(c))) / 86_400_000);
  return days > 0 ? Math.floor(days / 30) : 0;
}

/**
 * The late charge on `figure` (cents) for a claim: an OPEN claim gains the sheet's late percent of its
 * figure for every full 30 days it is overdue on the sheet's today, rounded half to even. A statement
 * never binds the charge; a settled claim has it frozen into its due.
 */
export function lateCents(c: Claim, figure: number): number {
  if (c.status !== 'OPEN' || figure < 0) return 0; // a correction takes no late charge
  const periods = overduePeriods(c, session.today);
  if (periods === 0) return 0;
  return roundHalfEven(figure * hundredths(settings.latePct) * periods, 10000);
}

/**
 * A claim's due in cents: the one fixed when it was settled, else its figure — the one its person's last
 * statement bound it to, else live at the rate of the grade in force on the claim's date (of `grades`, at
 * least the floor) — with its late charge on top; null when it has no figure.
 */
export function claimDueCents(c: Claim, grades: GradeFrom[]): number | null {
  if (c.due !== null) return cents(c.due);
  const figure = c.stated ? (c.statedDue === null ? null : cents(c.statedDue))
    : dueCents(cents(c.amount), gradeOn(grades, c.date), c.date);
  return figure === null ? null : figure + lateCents(c, figure);
}

/**
 * A due-total over `list` (one person's claims) in cents: the sum of the counted claims' figures.
 * n/a (null) when the grade in force on `today` has no rate on it, unless a counted claim has a figure
 * (settled, stated, or live at the grade in force on its own date) — then it is the sum of the figures there are.
 */
export function dueTotalCents(list: Claim[], grades: GradeFrom[], today: string | null, held = false): number | null {
  const counted = list.filter((c) => counts(c, held));
  const figures = counted.map((c) => claimDueCents(c, grades));
  if (rateOn(gradeOn(grades, today), today) === undefined && figures.every((f) => f === null)) return null;
  return figures.reduce<number>((sum, f) => sum + (f ?? 0), 0);
}

/** A claim's due-by (YYYY-MM-DD): its date plus the sheet's terms in days. */
export function dueBy(c: Claim): string {
  const [y, m, d] = c.date.split('-').map(Number);
  return new Date(Date.UTC(y, m - 1, d + Number(settings.terms))).toISOString().slice(0, 10);
}

/** Whether a claim is overdue: it is OPEN and its due-by is before the sheet's `today`. */
export function isOverdue(c: Claim, today: string | null): boolean {
  return c.status === 'OPEN' && today !== null && dueBy(c) < today;
}

/** A person's overdue claims that count (a `held` person's OPEN claims do not): how many, and their due in cents. */
export function overdueOf(list: Claim[], grades: GradeFrom[], today: string | null, held = false): { count: number; cents: number } {
  const overdue = list.filter((c) => counts(c, held) && isOverdue(c, today));
  return { count: overdue.length, cents: overdue.reduce((sum, c) => sum + (claimDueCents(c, grades) ?? 0), 0) };
}

/** Re-read the rates of `sheet` from the store; a reply for a sheet no longer active is dropped. */
export async function loadRates(sheet: string): Promise<void> {
  if (rates.sheet !== sheet) {
    rates.sheet = sheet;
    rates.list = [];
  }
  const list = await getJson<Rate[]>(`/api/sheets/${encodeURIComponent(sheet)}/rates`);
  if (session.sheet === sheet) {
    rates.sheet = sheet;
    rates.list = list;
  }
}

/** Set `grade`'s rate from `from` (null: from the beginning of time), replacing one already there. */
export async function setRate(grade: Grade, pct: string, from: string | null): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<Rate>('/api/rates', { sheet, user: session.user, grade, pct, from });
  if (rates.sheet !== sheet) return;
  const others = rates.list.filter((x) => !(x.grade === r.grade && x.from === r.from));
  rates.list = [...others, r].sort(byGradeAndFrom);
}
