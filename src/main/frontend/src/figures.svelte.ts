// The figures the screen shows, worked out in one place so the people list, the periods list and
// the summary panel always agree.
import { claims, claimsOf, cents, counts, type Claim, type ClaimStatus, countsAt, overdue, sheetTags, statusAt } from './claims.svelte';
import { gradeOn, isRetired, people, type Grade, type Person } from './people.svelte';
import { periodOf, type Period } from './periods.svelte';
import { openingOf } from './openings.svelte';
import { addDays, claimDueCents, rateOn, sharedParts } from './rates.svelte';
import { shownToday } from './session.svelte';
import { capCents } from './settings.svelte';
import { descendants } from './consolidated.svelte';
import { sheetGrades } from './grades.svelte';
import { personCutCents } from './pools.svelte';

/** The grade in force on the sheet's today. */
export function gradeNow(p: Person): Grade {
  return (shownToday() === null ? null : gradeOn(p.grades, shownToday())) ?? p.grade;
}

/** How the screen shows a person's name: `<name> (<grade in force today>)`, the plain name with no grade. */
export function shownName(p: Person): string {
  const g = gradeNow(p);
  return g ? `${p.name} (${g})` : p.name;
}

/** Active: the person has an OPEN or PENDING claim that counts, dated within the 30 days up to and
 *  including the sheet's today. */
export function isActive(p: Person): boolean {
  const today = shownToday();
  if (today === null) return false;
  const from = addDays(today, -29);
  return claimsOf(p.id).some(
    (c) => (c.status === 'OPEN' || c.status === 'PENDING') && counts(c) && from <= c.date && c.date <= today,
  );
}

/** A person's due-total in cents, held to the sheet's cap less their cut total, not below 0.00
 *  (n/a is not capped). */
export function personDueCents(p: Person): number | null {
  const sum = personUncappedDueCents(p);
  const cap = personCapCents(p);
  if (sum === null || cap === null) return sum;
  return Math.min(sum, Math.max(0, cap - Number(personCutCents(p.id))));
}

/** A person's cap in cents: the one in force on the date of their latest claim that counts (the
 *  sheet's today when they have none); null when there is none. */
function personCapCents(p: Person): number | null {
  let latest: string | null = null;
  for (const c of claimsOf(p.id)) {
    if (counts(c) && (latest === null || c.date > latest)) latest = c.date;
  }
  return capCents(latest);
}

/** How far a person's figures (their due-total plus their cut total) are above the cap, in cents:
 *  the part of their due-total the cap holds back (0 when none is, or n/a). A cut total alone above
 *  the cap is no excess, as there is no due-total for the cap to hold back. */
export function personExcessCents(p: Person): number {
  const sum = personUncappedDueCents(p);
  const cap = personCapCents(p);
  if (sum === null || cap === null) return 0;
  return Math.max(0, sum - Math.max(0, cap - Number(personCutCents(p.id))));
}

/** A claim's figure in cents for its own person: its due less its holders' parts (null: n/a). */
function ownDueCents(c: Claim, grades: Person['grades']): number | null {
  const due = claimDueCents(c, grades);
  return due === null || c.shares.length === 0 ? due : sharedParts(c, due)[0].cents;
}

/** The claims that count of which a person holds a share, each with its status and the person's
 *  part of its due in cents (claims with no figure left out). */
function heldParts(p: Person): { claim: Claim; cents: number }[] {
  const held: { claim: Claim; cents: number }[] = [];
  for (const c of claims.list) {
    if (c.shares.length === 0 || !c.shares.some((s) => s.personId === p.id) || !counts(c)) continue;
    const owner = people.list.find((x) => x.id === c.personId);
    const due = owner === undefined ? null : claimDueCents(c, owner.grades);
    if (due === null) continue;
    const part = sharedParts(c, due).find((x, i) => i > 0 && x.personId === p.id);
    if (part !== undefined) held.push({ claim: c, cents: part.cents });
  }
  return held;
}

/**
 * The sum of the already-rounded figures of their claims that count
 * (0 with none). null (n/a) when their grade in force on the sheet's today has no rate in force
 * then, unless a settled or stated claim, or one whose figure comes from another grade or from a
 * rate in force on a date up to today (one since ended), keeps a figure: then the sum of the figures there are.
 */
function personUncappedDueCents(p: Person): number | null {
  const counted = claimsOf(p.id).filter(counts);
  const held = heldParts(p);
  const figures = counted.map((c) => ownDueCents(c, p.grades)).filter((f): f is number => f !== null);
  const sum = figures.reduce((a, b) => a + b, 0) + held.reduce((a, h) => a + h.cents, 0);
  const today = shownToday();
  const noRateToday = today === null || rateOn(gradeNow(p), today) === null;
  // a figure fixed, or worked out under a grade other than the one in force today or under a rate
  // in force on a date up to today, keeps a figure
  const keeps = (c: (typeof counted)[number]): boolean =>
    (c.status === 'SETTLED' && c.settledDue !== null) || c.statedDue !== null
    || (today !== null && claimDueCents(c, p.grades) !== null
      && (gradeOn(p.grades, c.date) !== gradeOn(p.grades, today) || c.date <= today));
  // a part of a claim held keeps a figure too
  if (noRateToday && held.length === 0 && !counted.some(keeps)) return null;
  return sum;
}

/** A person's due-total for a period in cents: fixed for everyone on the sheet when it was closed
 *  or soft-closed (0 for a person added since); while open, the figures as shown now of their claims due by a date in it
 *  that counted by the status they had at the end of its last day (n/a skipped). */
export function personPeriodDueCents(person: Person, p: Period): number {
  if (p.closed || p.softClosed) {
    const fixed = p.closedTotals[String(person.id)];
    return fixed === undefined ? 0 : cents(fixed);
  }
  return claimsOf(person.id)
    .filter((c) => p.from <= c.dueBy && c.dueBy <= p.to && countsAt(c, p.to))
    .reduce((sum, c) => sum + (claimDueCents(c, person.grades) ?? 0), 0);
}

/** A person's carried figure for a period in cents: fixed for everyone on the sheet when it was
 *  closed or soft-closed (0 for a person added since); while open, the figures as shown now of their claims that
 *  count, belonging to a period (by due-by) ending before this one starts, that were still OPEN or
 *  PENDING at the end of this period's last day by the status log (n/a skipped; 0 with none), with the
 *  person's opening balance for the period added. */
export function personPeriodCarriedCents(person: Person, p: Period): number {
  if (p.closed || p.softClosed) {
    const fixed = p.closedCarried?.[String(person.id)];
    return fixed === undefined ? 0 : cents(fixed);
  }
  const opening = openingOf(person.id, p.id);
  return (opening === null ? 0 : cents(opening)) + claimsOf(person.id)
    .filter((c) => {
      const own = periodOf(c.dueBy);
      if (own === null || own.to >= p.from) return false;
      const status = statusAt(c, p.to);
      return (status === 'OPEN' || status === 'PENDING') && countsAt(c, p.to);
    })
    .reduce((sum, c) => sum + (claimDueCents(c, person.grades) ?? 0), 0);
}

/** A period's due-total in cents: the sum of the people's due-totals for it. */
export function periodDueCents(p: Period, people: Person[]): number {
  return people.reduce((sum, person) => sum + personPeriodDueCents(person, p), 0);
}

/** A person's overdue claims that count, and the sum of their dues in cents (skipping n/a). */
export function personOverdue(p: Person): { count: number; total: number } {
  const list = claimsOf(p.id).filter((c) => counts(c) && overdue(c));
  const total = list.reduce((sum, c) => sum + (claimDueCents(c, p.grades) ?? 0), 0);
  return { count: list.length, total };
}

/** Whole days from one yyyy-mm-dd date to another (negative when `to` is before `from`). */
function daysBetween(from: string, to: string): number {
  return Math.round((Date.parse(`${to}T00:00:00Z`) - Date.parse(`${from}T00:00:00Z`)) / 86_400_000);
}

/** A person's OPEN and PENDING claims that count, their dues in cents (skipping n/a) split by the
 *  claim's age on the sheet's today: 0 to 30 days (a claim dated after today included), 31 to 60, and 61 or more. */
export function personAged(p: Person): { d0to30: number; d31to60: number; d61: number } {
  const aged = { d0to30: 0, d31to60: 0, d61: 0 };
  const today = shownToday();
  for (const c of claimsOf(p.id)) {
    if ((c.status !== 'OPEN' && c.status !== 'PENDING') || !counts(c)) continue;
    const due = claimDueCents(c, p.grades);
    if (due === null) continue;
    const age = today === null ? 0 : daysBetween(c.date, today);
    if (age <= 30) aged.d0to30 += due;
    else if (age <= 60) aged.d31to60 += due;
    else aged.d61 += due;
  }
  return aged;
}

/** The sheet's OPEN and PENDING claims that count, their dues in cents by age: everyone's age
 *  buckets added up, not trimmed. */
export function sheetAged(): { d0to30: number; d31to60: number; d61: number } {
  return people.list.map(personAged).reduce(
    (a, b) => ({ d0to30: a.d0to30 + b.d0to30, d31to60: a.d31to60 + b.d31to60, d61: a.d61 + b.d61 }),
    { d0to30: 0, d31to60: 0, d61: 0 },
  );
}

/** The figures added up, leaving out the single highest and the single lowest when there are three or more. */
export function trimmedSum(figures: number[]): number {
  const sum = figures.reduce((a, b) => a + b, 0);
  return figures.length >= 3 ? sum - Math.max(...figures) - Math.min(...figures) : sum;
}

/** The sheet's overdue claims, and their dues in cents: everyone's overdue-total added up, trimmed. */
export function sheetOverdue(): { count: number; total: number } {
  const each = people.list.map(personOverdue);
  return { count: each.reduce((n, o) => n + o.count, 0), total: trimmedSum(each.map((o) => o.total)) };
}

/** The sheet's due-total in cents: everyone's due-total added up, skipping n/a, trimmed. */
export function sheetDueCents(): number {
  return trimmedSum(people.list.map(personDueCents).filter((d): d is number => d !== null));
}

/** Every status a claim is shown with; one no claim has counts 0. */
export const STATUSES = ['DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID', 'REVIEW'] as const;

/** Per status: how many of the sheet's claims have it. */
/** Per grade: the people not retired on it today, and their due-totals added up in cents (n/a skipped). */
export function gradeFigures(): { grade: Grade; people: Person[]; due: number }[] {
  return sheetGrades().map((grade) => {
    const on = people.list.filter((p) => !isRetired(p) && gradeNow(p) === grade);
    return { grade, people: on, due: on.reduce((sum, p) => sum + (personDueCents(p) ?? 0), 0) };
  });
}

export function statusCounts(): { status: (typeof STATUSES)[number]; count: number }[] {
  return STATUSES.map((status) => ({ status, count: claims.list.filter((c) => c.status === status).length }));
}

/** Per reason on the sheet's void reasons: how many VOID claims were voided with it. */
export function voidReasonCounts(reasons: string[]): { reason: string; count: number }[] {
  return reasons.map((reason) => ({
    reason,
    count: claims.list.filter((c) => c.status === 'VOID' && c.voidReason === reason).length,
  }));
}

/** A person's settled-total and open-total in cents: the figures of their SETTLED claims that count
 *  (frozen, corrections included), and of their OPEN and PENDING claims that count (n/a skipped).
 *  (each their own part when the claim is shared, and the parts they hold of others' claims).
 *  Together they make the person's due-total before the cap. */
export function personSplit(p: Person): { settled: number; open: number } {
  const split = { settled: 0, open: 0 };
  for (const c of claimsOf(p.id)) {
    if (!counts(c)) continue;
    const due = ownDueCents(c, p.grades) ?? 0;
    if (c.status === 'SETTLED') split.settled += due;
    else if (c.status === 'OPEN' || c.status === 'PENDING') split.open += due;
  }
  // the parts of claims they hold a share of count the same way
  for (const h of heldParts(p)) {
    if (h.claim.status === 'SETTLED') split.settled += h.cents;
    else if (h.claim.status === 'OPEN' || h.claim.status === 'PENDING') split.open += h.cents;
  }
  return split;
}

/** How many of a person's own claims have a status: OPEN or SETTLED, say. */
export function personStatusCount(p: Person, status: ClaimStatus): number {
  return claimsOf(p.id).filter((c) => c.status === status).length;
}

/** A person's score: the figures (cents / 100) of their SETTLED claims that count and correct nothing
 *  (corrections left out) divided by 100, minus 5 for every overdue claim of theirs that counts,
 *  rounded half to even to a whole number. */
export function personScore(p: Person): number {
  let settled = 0;
  for (const c of claimsOf(p.id)) {
    if (!counts(c) || c.status !== 'SETTLED' || (c.corrects ?? '') !== '') continue;
    settled += claimDueCents(c, p.grades) ?? 0;
  }
  // In units of 1/10000: settled cents, minus 5 * 10000 per overdue claim.
  const v = settled - 50_000 * personOverdue(p).count;
  const q = Math.floor(v / 10_000);
  const r = v - q * 10_000;
  const n = r > 5_000 || (r === 5_000 && q % 2 !== 0) ? q + 1 : q;
  return n === 0 ? 0 : n;
}

/** The sheet's settled-total and open-total in cents: everyone's figure added up, trimmed. */
export function sheetSplit(): { settled: number; open: number } {
  const each = people.list.map(personSplit);
  return { settled: trimmedSum(each.map((s) => s.settled)), open: trimmedSum(each.map((s) => s.open)) };
}

/** Per tag ever used on the sheet: the dues in cents of the claims that count which carry it, or
 *  whose person carries it, once (n/a skipped; a claim with two tags counts in both). */
export function tagDueTotals(): { tag: string; due: number }[] {
  return sheetTags.list.map((tag) => ({
    tag,
    due: claims.list.reduce((sum, c) => {
      if (!counts(c)) return sum;
      const p = people.list.find((x) => x.id === c.personId);
      if (!c.tags.includes(tag) && !(p?.tags.includes(tag) ?? false)) return sum;
      return sum + (p === undefined ? 0 : claimDueCents(c, p.grades) ?? 0);
    }, 0),
  }));
}

/** Per calendar month (yyyy-mm) any claim on the sheet is dated in, oldest first: the due-total of
 *  the claims dated in it that count. */
export function monthDueTotals(): { month: string; due: number }[] {
  const months = [...new Set(claims.list.map((c) => c.date.slice(0, 7)))].sort();
  return months.map((month) => ({
    month,
    due: claims.list.reduce((sum, c) => {
      if (c.date.slice(0, 7) !== month || !counts(c)) return sum;
      const p = people.list.find((x) => x.id === c.personId);
      return sum + (p === undefined ? 0 : claimDueCents(c, p.grades) ?? 0);
    }, 0),
  }));
}

/** A period's classic due-total in cents: fixed for everyone on the sheet when it was closed or
 *  soft-closed (as periodDueCents); while open, the figures as shown now of the claims due by a date
 *  in it that count by the status they have now (OPEN, SETTLED and PENDING; n/a skipped). */
export function classicPeriodDueCents(p: Period, list: Person[]): number {
  if (p.closed || p.softClosed) return periodDueCents(p, list);
  return list.reduce(
    (sum, person) =>
      sum
      + claimsOf(person.id)
        .filter((c) => p.from <= c.dueBy && c.dueBy <= p.to && counts(c))
        .reduce((s, c) => s + (claimDueCents(c, person.grades) ?? 0), 0),
    0,
  );
}

/** The sheet's classic due-total in cents: everyone's due-total added up, skipping n/a, not trimmed. */
export function classicSheetDueCents(): number {
  return people.list.map(personDueCents).reduce<number>((a, d) => a + (d ?? 0), 0);
}

/** The steward's dashboard over the sheet and all its descendants: how many claims are PENDING, how
 *  many are REVIEW, and how many overdue claims count. */
export function stewardDashboard(): { pending: number; review: number; overdue: number } {
  return {
    pending: claims.list.filter((c) => c.status === 'PENDING').length + (descendants.statusCounts.PENDING ?? 0),
    review: claims.list.filter((c) => c.status === 'REVIEW').length + (descendants.statusCounts.REVIEW ?? 0),
    overdue: sheetOverdue().count + descendants.overdueCount,
  };
}

/** How many claims belong to a period (by due-by), VOID and DELETED claims left out. */
export function periodClaimsCount(p: Period): number {
  return claims.list.filter(
    (c) => p.from <= c.dueBy && c.dueBy <= p.to && c.status !== 'VOID' && c.status !== 'DELETED',
  ).length;
}
