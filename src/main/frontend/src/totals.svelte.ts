// The sheet's figures, computed in one place so every panel that shows one shows the same value.
import { people, type Person } from './people.svelte';
import { claims, claimedOf, claimsOf, type ClaimStatus } from './claims.svelte';
import { dueTotalCents, overdueOf } from './rates.svelte';
import { session } from './session.svelte';
import { settings } from './settings.svelte';

export const STATUSES: ClaimStatus[] = ['DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID'];

/** The sheet's cap in cents; null when there is none. */
function capCents(): number | null {
  return settings.cap === null || settings.cap === '' ? null : Math.round(Number(settings.cap) * 100);
}

/** The sum of a person's counted claims' figures in cents, before the cap; null (n/a) when their
 *  grade has no rate on the sheet's today and no settled claim keeps a figure. */
function figuresOf(p: Person): number | null {
  return dueTotalCents(claimsOf(p.id), p.grades, session.today, p.holds);
}

/** A person's due-total in cents: the sum of their figures, at most the sheet's cap; null (n/a),
 *  which is not capped, as for {@link figuresOf}. Everything that adds up due-totals uses this. */
export function dueTotalOf(p: Person): number | null {
  const sum = figuresOf(p);
  const cap = capCents();
  return sum !== null && cap !== null && sum > cap ? cap : sum;
}

/** A person's excess in cents: how far the sum of their figures is above the cap; 0 otherwise. */
export function excessOf(p: Person): number {
  const sum = figuresOf(p);
  const cap = capCents();
  return sum !== null && cap !== null && sum > cap ? sum - cap : 0;
}

/** A person's overdue claims that count: how many, and their due in cents. */
export function overdueFor(p: Person): { count: number; cents: number } {
  return overdueOf(claimsOf(p.id), p.grades, session.today, p.holds);
}

/** The sheet's claimed-total: everyone's claimed added up (an OPEN claim within its person's hold counts in neither, unless bound). */
export function sheetClaimedCents(): number {
  return people.list.reduce((sum, p) => sum + claimedOf(p.id, p.holds), 0);
}

/** The sheet's due-total: everyone's due-total added up, skipping those that are n/a. */
export function sheetDueCents(): number {
  return people.list.reduce((sum, p) => sum + (dueTotalOf(p) ?? 0), 0);
}

/** The sheet's overdue count and overdue-total: everyone's added up. */
export function sheetOverdue(): { count: number; cents: number } {
  return people.list.reduce(
    (sum, p) => { const o = overdueFor(p); return { count: sum.count + o.count, cents: sum.cents + o.cents }; },
    { count: 0, cents: 0 },
  );
}

/** The number of the sheet's claims in each status. */
export function statusCounts(): { status: ClaimStatus; count: number }[] {
  return STATUSES.map((s) => ({ status: s, count: claims.list.filter((c) => c.status === s).length }));
}
