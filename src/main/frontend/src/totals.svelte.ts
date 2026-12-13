// The sheet-wide figures shown in more than one place (the header, the rollup, the summary),
// computed once here so every place that repeats one shows the same value.
import { people, liveClaims, gradeOf, type Grade } from './people.svelte';
import { claims, claimsOf, counts, type ClaimStatus } from './claims.svelte';
import { crews, crewDueCents } from './crews.svelte';
import { isRestricted } from './settings.svelte';
import { descendants } from './consolidated.svelte';
import { session } from './session.svelte';
import { personDueCents, claimDueCents, showDue, showHundredths, overdueOf, settledOpenOf, agedOf, isReviewLate, isPendingLate } from './rates.svelte';

/** Every status the summary reports, in the order it shows them; one no claim has counts 0. */
export const STATUSES: ClaimStatus[] = ['DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID', 'REVIEW'];

/** The due-total of the people on the grade today (retired people left out), as their rows show
 *  them (a due-total that is n/a adds nothing). */
export function gradeDueCents(grade: Grade): bigint {
  let cents = 0n;
  for (const p of people.list) {
    if (p.retiredFrom !== null || gradeOf(p) !== grade) continue;
    cents += personDueCents(liveClaims(p, claimsOf(p.id)), p) ?? 0n;
  }
  return cents;
}

/** Per status: how many claims on the sheet have it. */
export function statusCounts(): { status: ClaimStatus; count: number }[] {
  return STATUSES.map((status) => ({ status, count: claims.list.filter((c) => c.status === status).length }));
}

/** The steward's dashboard, over the sheet and all its descendants: how many of their claims are
 *  PENDING, how many are in REVIEW, and how many overdue claims count (as each sheet's rollup's
 *  overdue count). The descendants add nothing until their figures for this sheet are read. */
export function stewardDashboard(): { pending: number; review: number; overdue: number } {
  const below = descendants.sheet === session.sheet ? descendants : null;
  return {
    pending: claims.list.filter((c) => c.status === 'PENDING').length + (below?.statusCounts.PENDING ?? 0),
    review: claims.list.filter((c) => c.status === 'REVIEW').length + (below?.statusCounts.REVIEW ?? 0),
    overdue: sheetOverdueCents().count + (below?.overdueCount ?? 0),
  };
}

/** How many REVIEW claims on the sheet are assigned to `user`. */
export function myReviewsCount(user: string): number {
  return claims.list.filter((c) => c.status === 'REVIEW' && c.reviewAssignee === user).length;
}

/** How many claims on the sheet are late for review (see isReviewLate). */
export function reviewLateCount(): number {
  return claims.list.filter(isReviewLate).length;
}

/** How many claims on the sheet are late while pending (see isPendingLate). */
export function pendingLateCount(): number {
  return claims.list.filter(isPendingLate).length;
}

/** People's figures added up, leaving out the single highest and the single lowest when three or
 *  more people have a figure. */
export function trimmedSum(figures: bigint[]): bigint {
  let sum = 0n;
  for (const f of figures) sum += f;
  if (figures.length < 3) return sum;
  let max = figures[0];
  let min = figures[0];
  for (const f of figures) {
    if (f > max) max = f;
    if (f < min) min = f;
  }
  return sum - max - min;
}

/** Everyone's due-total added up (trimmed, see trimmedSum); a person whose due-total is n/a has no
 *  figure and is skipped. */
export function sheetDueTotal(): string {
  return showDue(sheetDueCents());
}

/** The sheet's due-total (see sheetDueTotal) in cents. */
export function sheetDueCents(): bigint {
  const figures: bigint[] = [];
  for (const p of people.list) {
    const due = personDueCents(liveClaims(p, claimsOf(p.id)), p);
    if (due !== null) figures.push(due);
  }
  return trimmedSum(figures);
}

/** The sheet's classic due-total in cents: everyone's due-total simply added up (not trimmed); a
 *  person whose due-total is n/a adds nothing. */
export function classicSheetDueCents(): bigint {
  let cents = 0n;
  for (const p of people.list) cents += personDueCents(liveClaims(p, claimsOf(p.id)), p) ?? 0n;
  return cents;
}

/** Everyone's overdue claims that count, and their dues added up (each person's overdue-total is a
 *  figure; the total is trimmed, see trimmedSum — the count is not). */
export function sheetOverdue(): { count: number; total: string } {
  const o = sheetOverdueCents();
  return { count: o.count, total: showHundredths(o.cents) };
}

/** The sheet's overdue count and overdue-total (see sheetOverdue), the total in cents. */
export function sheetOverdueCents(): { count: number; cents: bigint } {
  let count = 0;
  const figures: bigint[] = [];
  for (const p of people.list) {
    const o = overdueOf(liveClaims(p, claimsOf(p.id)), p);
    count += o.count;
    figures.push(o.cents);
  }
  return { count, cents: trimmedSum(figures) };
}

/** Everyone's settled-total and open-total, each added up trimmed (see trimmedSum). */
export function sheetSettledOpen(): { settled: string; open: string } {
  const settled: bigint[] = [];
  const open: bigint[] = [];
  for (const p of people.list) {
    const t = settledOpenOf(liveClaims(p, claimsOf(p.id)), p);
    settled.push(t.settled);
    open.push(t.open);
  }
  return { settled: showHundredths(trimmedSum(settled)), open: showHundredths(trimmedSum(open)) };
}

/** Everyone's age buckets (see agedOf) added up, each simply added up (not trimmed). */
export function sheetAged(): { upTo30: string; upTo60: string; over60: string } {
  let upTo30 = 0n;
  let upTo60 = 0n;
  let over60 = 0n;
  for (const p of people.list) {
    const a = agedOf(liveClaims(p, claimsOf(p.id)), p);
    upTo30 += a.upTo30;
    upTo60 += a.upTo60;
    over60 += a.over60;
  }
  return { upTo30: showHundredths(upTo30), upTo60: showHundredths(upTo60), over60: showHundredths(over60) };
}

/** Per tag ever used on the sheet, sorted: the dues of the claims that count (see liveClaims)
 *  carrying it, or whose person carries it, added up; a claim with several tags counts in each,
 *  and once for a tag both it and its person carry. */
export function tagDueTotals(): { tag: string; total: string }[] {
  const totals = new Map<string, bigint>(claims.tags.map((t) => [t, 0n]));
  for (const p of people.list) {
    for (const t of p.tags ?? []) if (!totals.has(t)) totals.set(t, 0n);
    for (const c of liveClaims(p, claimsOf(p.id)).filter(counts)) {
      const tags = new Set([...(c.tags ?? []), ...(p.tags ?? [])]);
      if (tags.size === 0) continue;
      const due = claimDueCents(c, p) ?? 0n;
      for (const t of tags) totals.set(t, (totals.get(t) ?? 0n) + due);
    }
  }
  return [...totals.keys()].sort().map((tag) => ({ tag, total: showHundredths(totals.get(tag)!) }));
}

/** Per calendar month (yyyy-mm) any claim on the sheet is dated in, sorted: the dues of the claims
 *  that count (see liveClaims) dated in that month, added up (0.00 for a month none counts in). */
export function monthDueTotals(): { month: string; total: string }[] {
  const totals = new Map<string, bigint>(claims.list.map((c) => [c.date.slice(0, 7), 0n]));
  for (const p of people.list) {
    for (const c of liveClaims(p, claimsOf(p.id)).filter(counts)) {
      const month = c.date.slice(0, 7);
      totals.set(month, (totals.get(month) ?? 0n) + (claimDueCents(c, p) ?? 0n));
    }
  }
  return [...totals.keys()].sort().map((month) => ({ month, total: showHundredths(totals.get(month)!) }));
}

/** Names as the store compares them: trimmed and lower-cased. */
export function nameKey(name: string): string {
  return name.trim().toLowerCase();
}

/** The signed-in user's own figures: the due-total and overdue-total of the person on the sheet
 *  whose name or alias is, as names are compared, the user's name; null when there is none. */
export function myFigures(user: string): { due: string; overdue: string } | null {
  const p = myPerson(user);
  if (!p) return null;
  const live = liveClaims(p, claimsOf(p.id));
  return { due: showDue(personDueCents(live, p)), overdue: showHundredths(overdueOf(live, p).cents) };
}

/** The person on the sheet whose name or alias is, as names are compared, the user's name. */
function myPerson(user: string) {
  const key = nameKey(user);
  if (!key) return undefined;
  return people.list.find((q) => nameKey(q.name) === key || (q.aliases ?? []).some((a) => nameKey(a) === key));
}

/** The ids of the people a restricted user sees on the people list: the person with the user's
 *  name (see myFigures) and the leads and members of every crew that person leads or belongs to.
 *  Null when the user is not restricted (they see everyone). Every figure stays over everyone. */
export function visiblePeople(user: string): Set<number> | null {
  if (!isRestricted(user)) return null;
  const ids = new Set<number>();
  const p = myPerson(user);
  if (!p) return ids;
  ids.add(p.id);
  for (const c of crews.list) {
    if (c.leadId !== p.id && !c.members.some((m) => m.personId === p.id)) continue;
    if (c.leadId !== null) ids.add(c.leadId);
    for (const m of c.members) ids.add(m.personId);
  }
  return ids;
}

/** The signed-in user's crew total: the due-totals of the crews led by the person who has the
 *  user's name (see myFigures), added up; null when there is no such person or they lead no crew. */
export function myCrewDueTotal(user: string): string | null {
  const p = myPerson(user);
  if (!p) return null;
  const led = crews.list.filter((c) => c.leadId === p.id);
  if (led.length === 0) return null;
  let cents = 0n;
  for (const c of led) cents += crewDueCents(c);
  return showHundredths(cents);
}

/** The signed-in user's watched total: the due-totals of the people they watch, as their rows show
 *  them, simply added up (a due-total that is n/a adds nothing); 0.00 when they watch no one. */
export function watchedDueTotal(): string {
  let cents = 0n;
  for (const p of people.list) {
    if (!p.watched) continue;
    cents += personDueCents(liveClaims(p, claimsOf(p.id)), p) ?? 0n;
  }
  return showHundredths(cents);
}
