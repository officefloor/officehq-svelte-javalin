// The figures the screen shows, worked out in one place so the people list, the periods list and
// the summary panel always agree.
import { claims, claimsOf, cents, counts } from './claims.svelte';
import { gradeOn, type Grade, type Person } from './people.svelte';
import { type Period } from './periods.svelte';
import { claimDueCents, rateOn } from './rates.svelte';
import { session } from './session.svelte';

/** The grade in force on the sheet's today. */
export function gradeNow(p: Person): Grade {
  return (session.today === null ? null : gradeOn(p.grades, session.today)) ?? p.grade;
}

/**
 * A person's due-total in cents: the sum of the already-rounded figures of their claims that count
 * (0 with none). null (n/a) when their grade in force on the sheet's today has no rate in force
 * then, unless a settled or stated claim, or one whose figure comes from another grade, keeps a
 * figure: then the sum of the figures there are.
 */
export function personDueCents(p: Person): number | null {
  const counted = claimsOf(p.id).filter(counts);
  const figures = counted.map((c) => claimDueCents(c, p.grades)).filter((f): f is number => f !== null);
  const sum = figures.reduce((a, b) => a + b, 0);
  const today = session.today;
  const noRateToday = today === null || rateOn(gradeNow(p), today) === null;
  // a figure fixed, or worked out under a grade other than the one in force today, keeps a figure
  const keeps = (c: (typeof counted)[number]): boolean =>
    (c.status === 'SETTLED' && c.settledDue !== null) || (c.statedDue !== null && c.status !== 'PENDING')
    || (today !== null && claimDueCents(c, p.grades) !== null && gradeOn(p.grades, c.date) !== gradeOn(p.grades, today));
  if (noRateToday && !counted.some(keeps)) return null;
  return sum;
}

/** A period's due-total in cents: fixed when it was closed; while open, the figures of the claims
 *  that count whose date falls in it (n/a skipped). */
export function periodDueCents(p: Period, people: Person[]): number {
  if (p.closed && p.closedTotal !== null) return cents(p.closedTotal);
  const grades = new Map(people.map((x) => [x.id, x.grades]));
  let sum = 0;
  for (const c of claims.list) {
    const personGrades = grades.get(c.personId);
    if (!counts(c) || personGrades === undefined || c.date < p.from || c.date > p.to) continue;
    sum += claimDueCents(c, personGrades) ?? 0;
  }
  return sum;
}
