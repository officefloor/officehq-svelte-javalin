// The sheet's figures, computed in one place so every panel that shows one shows the same value.
import { people, personTagsOf, type Person } from './people.svelte';
import { claims, claimedOf, claimedHolds, liveHolds, cents, claimsOf, counts, isOpen, partCents, sharesOf, sheetTags, tagsOf, type Claim, type ClaimStatus } from './claims.svelte';
import { claimDueCents, dueTotalCents, holderPartCents, overdueOf } from './rates.svelte';
import { session, shownToday } from './session.svelte';
import { descendants } from './consolidated.svelte';
import { capOn, settings, type Role } from './settings.svelte';
import { personCutCents } from './cuts.svelte';

export const STATUSES: ClaimStatus[] = ['DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID', 'REVIEW'];

/** A person's cap in cents: the one in force on the date of their latest claim that counts (with none counting,
 *  on the sheet's today); null when there is none. */
function capCents(p: Person): number | null {
  const holds = liveHolds(p);
  let latest: string | null = null;
  for (const c of claimsOf(p.id)) {
    if (counts(c, holds) && (latest === null || c.date > latest)) latest = c.date;
  }
  const cap = capOn(latest ?? shownToday());
  return cap === null ? null : Math.round(Number(cap) * 100);
}

/** The cap a person's due-total is held to, in cents: their cap ({@link capCents}) less their cut total, not below 0;
 *  null when there is no cap. */
function capFor(p: Person): number | null {
  const cap = capCents(p);
  return cap === null ? null : Math.max(0, cap - Number(personCutCents(p.id)));
}

/** The sum of a person's counted claims' figures in cents, before the cap; null (n/a) when their
 *  grade has no rate on the sheet's today and no settled claim keeps a figure. */
function figuresOf(p: Person): number | null {
  const sum = dueTotalCents(claimsOf(p.id), p.grades, shownToday(), liveHolds(p));
  const parts = sharedPartsOf(p);
  if (sum === null && !parts.holds) return null;
  return (sum ?? 0) + parts.settled + parts.open;
}

/**
 * How shared claims move a person's figures, in cents, split by the claim's status (SETTLED, or open): plus the parts
 * they hold of other people's counted claims, less the holders' parts of their own counted claims. A holder's part is
 * worked out at their own grade's rate ({@link partOf}). `holds`: whether they hold a part with a figure (their
 * due-total is then not n/a).
 */
function sharedPartsOf(p: Person): { settled: number; open: number; holds: boolean } {
  const parts = { settled: 0, open: 0, holds: false };
  const add = (c: Claim, cents: number) => {
    if (c.status === 'SETTLED') parts.settled += cents;
    else parts.open += cents;
  };
  if (claims.shares.length === 0) return parts;
  const own = liveHolds(p);
  for (const c of claimsOf(p.id)) {
    const shares = sharesOf(c.id);
    if (shares.length === 0 || !counts(c, own)) continue;
    const due = claimDueCents(c, p.grades);
    if (due === null) continue;
    for (const s of shares) add(c, -(partOf(c, due, s.personId, s.share) ?? 0));
  }
  for (const s of claims.shares) {
    if (s.personId !== p.id) continue;
    const c = claims.list.find((x) => x.id === s.claimId);
    const owner = c ? people.list.find((x) => x.id === c.personId) : undefined;
    if (!c || !owner || !counts(c, liveHolds(owner))) continue;
    const due = claimDueCents(c, owner.grades);
    if (due === null) continue;
    const part = partOf(c, due, p.id, s.share);
    if (part === null) continue;
    parts.holds = true;
    add(c, part);
  }
  return parts;
}

/**
 * A holder's part of a shared claim with a figure (`due`, cents), in cents: a SETTLED claim keeps its parts frozen,
 * its due times the share divided by 100 rounded half to even; any other, the claim's amount times the share / 100
 * times the rate of the holder's own grade in force on the claim's date / 100, rounded like the claim. null when the
 * holder's grade has no rate there (a part of 0.00).
 */
function partOf(c: Claim, due: number, holderId: number, share: string): number | null {
  if (c.due !== null) return partCents(due, share);
  const holder = people.list.find((x) => x.id === holderId);
  return holder ? holderPartCents(c, holder.grades, share) : null;
}

/** A person's due-total in cents: the sum of their figures, at most the sheet's cap less their cut total
 *  ({@link capFor}); null (n/a), which is not capped, as for {@link figuresOf}. Everything that adds up
 *  due-totals uses this. */
export function dueTotalOf(p: Person): number | null {
  const sum = figuresOf(p);
  const cap = capFor(p);
  return sum !== null && cap !== null && sum > cap ? cap : sum;
}

/** A person's excess in cents: how far the sum of their figures is above the cap less their cut total; 0 otherwise. */
export function excessOf(p: Person): number {
  const sum = figuresOf(p);
  const cap = capFor(p);
  return sum !== null && cap !== null && sum > cap ? sum - cap : 0;
}

/** A person's overdue claims that count: how many, and their due in cents. */
export function overdueFor(p: Person): { count: number; cents: number } {
  return overdueOf(claimsOf(p.id), p.grades, shownToday(), liveHolds(p));
}

/** A person's due on their open (OPEN, PENDING) claims that count, split by the claim's age on the sheet's
 *  today (days from its date): 0 to 30, 31 to 60, and 61 or more, in cents. A claim dated after today is 0 to 30. */
export function agedFor(p: Person): { d0to30: number; d31to60: number; d61: number } {
  const aged = { d0to30: 0, d31to60: 0, d61: 0 };
  const today = shownToday();
  const holds = liveHolds(p);
  for (const c of claimsOf(p.id)) {
    if (!isOpen(c) || !counts(c, holds)) continue;
    const due = claimDueCents(c, p.grades) ?? 0;
    const age = today === null ? 0 : Math.round((Date.parse(today) - Date.parse(c.date)) / 86_400_000);
    if (age <= 30) aged.d0to30 += due;
    else if (age <= 60) aged.d31to60 += due;
    else aged.d61 += due;
  }
  return aged;
}

/** The first day (YYYY-MM-DD) of the `days` days up to and including `today`. */
function windowFrom(today: string, days: number): string {
  const d = new Date(today + 'T00:00:00Z');
  d.setUTCDate(d.getUTCDate() - (days - 1));
  return d.toISOString().slice(0, 10);
}

/** The first day (YYYY-MM-DD) of the 30 days up to and including `today`. */
function activeFrom(today: string): string {
  return windowFrom(today, 30);
}

/** A person's settled figure in cents: the dues frozen on their SETTLED claims dated within the 90 days
 *  up to and including the sheet's today. */
export function recentSettledCents(p: Person): number {
  const today = shownToday();
  if (today === null) return 0;
  const from = windowFrom(today, 90);
  return claimsOf(p.id).reduce((sum, c) =>
    sum + (c.status === 'SETTLED' && c.due !== null && from <= c.date && c.date <= today ? cents(c.due) : 0), 0);
}

/** Whether a person is active: they have an open (OPEN, PENDING) claim that counts, dated within the
 *  30 days up to and including the sheet's today. */
export function isActive(p: Person): boolean {
  const today = shownToday();
  if (today === null) return false;
  const from = activeFrom(today);
  return claimsOf(p.id).some((c) => isOpen(c) && counts(c, liveHolds(p)) && from <= c.date && c.date <= today);
}

/** The sheet's claimed-total: everyone's claimed added up (a held claim still counts). */
export function sheetClaimedCents(): number {
  return people.list.reduce((sum, p) => sum + claimedOf(p.id, claimedHolds(p)), 0);
}

/** The figures added up, leaving out the single highest and the single lowest when there are three or more. */
export function trimmedSum(values: number[]): number {
  const sum = values.reduce((a, b) => a + b, 0);
  return values.length < 3 ? sum : sum - Math.max(...values) - Math.min(...values);
}

/** The sheet's due-total: everyone's due-total added up, skipping those that are n/a, trimmed as for {@link trimmedSum}. */
export function sheetDueCents(): number {
  return trimmedSum(people.list.map(dueTotalOf).filter((d): d is number => d !== null));
}

/** The sheet's classic due-total: everyone's due-total added up, skipping those that are n/a, not trimmed. */
export function classicSheetDueCents(): number {
  return people.list.reduce((sum, p) => sum + (dueTotalOf(p) ?? 0), 0);
}

/** The sheet's overdue count (everyone's added up) and overdue-total (trimmed as for {@link trimmedSum}). */
export function sheetOverdue(): { count: number; cents: number } {
  const each = people.list.map(overdueFor);
  return { count: each.reduce((n, o) => n + o.count, 0), cents: trimmedSum(each.map((o) => o.cents)) };
}

/** The sheet's age buckets: everyone's age buckets ({@link agedFor}) added up (not trimmed). */
export function sheetAged(): { d0to30: number; d31to60: number; d61: number } {
  const aged = { d0to30: 0, d31to60: 0, d61: 0 };
  for (const p of people.list) {
    const a = agedFor(p);
    aged.d0to30 += a.d0to30;
    aged.d31to60 += a.d31to60;
    aged.d61 += a.d61;
  }
  return aged;
}

/** The number of the sheet's claims in each status. */
export function statusCounts(): { status: ClaimStatus; count: number }[] {
  return STATUSES.map((s) => ({ status: s, count: claims.list.filter((c) => c.status === s).length }));
}

/** How many of a person's claims are in `status`, as the header counts them for the sheet. */
export function personStatusCount(p: Person, status: ClaimStatus): number {
  return claimsOf(p.id).filter((c) => c.status === status).length;
}

/** The day (YYYY-MM-DD) a REVIEW claim went to REVIEW: the sheet's today of its latest REVIEW log entry; null otherwise. */
export function reviewDayOf(c: Claim): string | null {
  if (c.status !== 'REVIEW') return null;
  for (let i = c.log.length - 1; i >= 0; i--) {
    if (c.log[i].status === 'REVIEW') return c.log[i].date;
  }
  return null;
}

/** Whether a claim is late for review: REVIEW, and its review day plus the sheet's review SLA days is before
 *  the sheet's today. With no SLA set, no claim is late. */
export function isReviewLate(c: Claim, today: string | null = shownToday()): boolean {
  const day = reviewDayOf(c);
  if (day === null || today === null || settings.reviewSla === '') return false;
  const d = new Date(day + 'T00:00:00Z');
  d.setUTCDate(d.getUTCDate() + Number(settings.reviewSla));
  return d.toISOString().slice(0, 10) < today;
}

/** How many claims on the sheet are late for review ({@link isReviewLate}). */
export function reviewLateCount(): number {
  return claims.list.filter((c) => isReviewLate(c)).length;
}

/** The day (YYYY-MM-DD) a PENDING claim went to PENDING: the sheet's today of its latest PENDING log entry; null otherwise. */
export function pendingDayOf(c: Claim): string | null {
  if (c.status !== 'PENDING') return null;
  for (let i = c.log.length - 1; i >= 0; i--) {
    if (c.log[i].status === 'PENDING') return c.log[i].date;
  }
  return null;
}

/** Whether a claim is late pending: PENDING, and its pending day plus the sheet's pending SLA days is before
 *  the sheet's today. With no SLA set, no claim is late. */
export function isPendingLate(c: Claim, today: string | null = shownToday()): boolean {
  const day = pendingDayOf(c);
  if (day === null || today === null || settings.pendingSla === '') return false;
  const d = new Date(day + 'T00:00:00Z');
  d.setUTCDate(d.getUTCDate() + Number(settings.pendingSla));
  return d.toISOString().slice(0, 10) < today;
}

/** How many claims on the sheet are late pending ({@link isPendingLate}). */
export function pendingLateCount(): number {
  return claims.list.filter((c) => isPendingLate(c)).length;
}

/** A person's settled-total and open-total in cents: the due of their SETTLED claims that count (at their
 *  frozen figures, corrections included) and of their open (OPEN, PENDING) claims that count. Together they
 *  make the sum of their figures before the cap ({@link figuresOf}); a claim with no figure adds 0. */
export function splitTotalsOf(p: Person): { settled: number; open: number } {
  const holds = liveHolds(p);
  const split = { settled: 0, open: 0 };
  for (const c of claimsOf(p.id)) {
    if (!counts(c, holds)) continue;
    const due = claimDueCents(c, p.grades) ?? 0;
    if (c.status === 'SETTLED') split.settled += due;
    else if (isOpen(c)) split.open += due;
  }
  const parts = sharedPartsOf(p);
  split.settled += parts.settled;
  split.open += parts.open;
  return split;
}

/** A person's score's settled figure in cents: the due of their SETTLED claims that count and correct nothing. */
function scoreSettledCents(p: Person): number {
  const holds = liveHolds(p);
  let settled = 0;
  for (const c of claimsOf(p.id)) {
    if (c.status === 'SETTLED' && !c.corrects && counts(c, holds)) settled += claimDueCents(c, p.grades) ?? 0;
  }
  return settled;
}

/** A person's score: their settled figure (the due of their SETTLED claims that count, corrections left out)
 *  divided by 100, minus 5 for every overdue claim of theirs that counts, rounded half to even to a whole number. */
export function scoreOf(p: Person): number {
  const settled = scoreSettledCents(p); // cents: the figure divided by 100 is cents / 10 000
  let q = Math.floor(settled / 10_000);
  const r = settled - q * 10_000;
  if (r > 5_000 || (r === 5_000 && q % 2 !== 0)) q += 1;
  const score = q - 5 * overdueFor(p).count;
  return score === 0 ? 0 : score;
}

/** A person's band by the sheet's score thresholds: HIGH at or above the high one, MID at or above the mid one,
 *  else LOW; blank while either threshold is blank. */
export function bandOf(p: Person): '' | 'HIGH' | 'MID' | 'LOW' {
  if (settings.scoreMid === '' || settings.scoreHigh === '') return '';
  const score = scoreOf(p);
  if (score >= Number(settings.scoreHigh)) return 'HIGH';
  if (score >= Number(settings.scoreMid)) return 'MID';
  return 'LOW';
}

/** The sheet's settled-total and open-total: everyone's added up, each trimmed as for {@link trimmedSum}. */
export function sheetSplitTotals(): { settled: number; open: number } {
  const each = people.list.map(splitTotalsOf);
  return { settled: trimmedSum(each.map((s) => s.settled)), open: trimmedSum(each.map((s) => s.open)) };
}

/** The due-total of every tag ever used on the sheet, sorted by tag: the due of the claims that count which carry
 *  it, or whose person carries it, in cents (a claim with two tags counts in both, and once for a tag both it and its
 *  person carry; a claim with no figure adds 0). */
export function tagDueTotals(): { tag: string; cents: number }[] {
  const totals = new Map([...new Set([...sheetTags(), ...people.list.flatMap(personTagsOf)])].sort().map((t) => [t, 0]));
  for (const p of people.list) {
    const holds = liveHolds(p);
    const own = personTagsOf(p);
    for (const c of claimsOf(p.id)) {
      if (!counts(c, holds)) continue;
      const due = claimDueCents(c, p.grades) ?? 0;
      for (const t of new Set([...tagsOf(c), ...own])) totals.set(t, (totals.get(t) ?? 0) + due);
    }
  }
  return [...totals].map(([tag, cents]) => ({ tag, cents }));
}

/** The due-total of every calendar month (YYYY-MM) any claim on the sheet is dated in, sorted by month: the due
 *  of the claims dated in it that count, in cents (a claim with no figure adds 0). */
export function monthDueTotals(): { month: string; cents: number }[] {
  const totals = new Map<string, number>();
  for (const c of claims.list) totals.set(c.date.slice(0, 7), 0);
  for (const p of people.list) {
    const holds = liveHolds(p);
    for (const c of claimsOf(p.id)) {
      if (!counts(c, holds)) continue;
      const month = c.date.slice(0, 7);
      totals.set(month, (totals.get(month) ?? 0) + (claimDueCents(c, p.grades) ?? 0));
    }
  }
  return [...totals].sort(([a], [b]) => a.localeCompare(b)).map(([month, cents]) => ({ month, cents }));
}

/** The comparison form of a name or alias, as the store compares names (trimmed, lower-cased). */
export function nameKey(text: string): string {
  return text.trim().toLowerCase();
}

/** The person on the sheet whose name or an alias is, as names are compared, the signed-in user's name;
 *  null when there is no such person. */
export function myPerson(): Person | null {
  const user = session.user;
  if (user === null) return null;
  const key = nameKey(user);
  return people.list.find((p) => nameKey(p.name) === key || p.aliases.some((a) => nameKey(a) === key)) ?? null;
}

/** The role the signed-in user acts in on the sheet's today (the as-of date while one is shown): a steward while
 *  a delegation of the steward role to them holds that day, else the role set for them (clerk unless set). */
export function myRole(): Role {
  const user = session.user;
  const today = session.today;
  if (user === null) return 'clerk';
  if (today !== null && settings.delegations.some((d) => d.user === user && d.from <= today && today <= d.to)) return 'steward';
  return settings.roles.find((r) => r.user === user)?.role ?? 'clerk';
}

/** The steward's dashboard: over the sheet and all its descendants, how many claims are PENDING, how many REVIEW,
 *  and how many are overdue claims that count; null when the signed-in user is not a steward. */
export function stewardDashboard(): { pending: number; review: number; overdue: number } | null {
  if (myRole() !== 'steward') return null;
  const below = descendants.figures;
  return {
    pending: claims.list.filter((c) => c.status === 'PENDING').length + (below.statusCounts.PENDING ?? 0),
    review: claims.list.filter((c) => c.status === 'REVIEW').length + (below.statusCounts.REVIEW ?? 0),
    overdue: sheetOverdue().count + below.overdueCount,
  };
}
