// The sheet-wide figures, computed one way for every place that shows them (the header, the
// rollup and the summary), so each repetition always equals the figure it repeats.
import type { ClaimStatus, Person } from './people.svelte';
import { personDue, overdueCents, pendingLate, reviewLate } from './rates.svelte';

/** Every claim status, in the order the screen lists them. */
export const STATUSES: ClaimStatus[] = ['DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID', 'REVIEW'];

/**
 * The figures added up, trimmed: with three or more, the single highest and the single lowest
 * are left out.
 */
export function trimmedSum(figures: number[]): number {
  const sum = figures.reduce((a, b) => a + b, 0);
  return figures.length >= 3 ? sum - Math.max(...figures) - Math.min(...figures) : sum;
}

/** The sheet's due-total, in cents: everyone's due-total (n/a is no figure), trimmed. */
export function sheetDueCents(list: Person[], today: string | null): number {
  return trimmedSum(list.map((p) => personDue(p, today)).filter((d): d is number => d !== null));
}

/** The sheet's classic due-total, in cents: everyone's due-total (n/a is no figure), not trimmed. */
export function sheetClassicDueCents(list: Person[], today: string | null): number {
  return list.reduce((sum, p) => sum + (personDue(p, today) ?? 0), 0);
}

/** The sheet's overdue-total, in cents: everyone's counted overdue claims' dues, trimmed. */
export function sheetOverdueCents(list: Person[], today: string | null): number {
  return trimmedSum(list.map((p) => overdueCents(p, today)));
}

/** The count of the sheet's claims with the status. */
/** The count of the sheet's claims that are review-late on the day. */
export function reviewLateCount(list: Person[], today: string | null): number {
  return list.reduce((n, p) => n + p.claims.filter((c) => reviewLate(c, today)).length, 0);
}

/** The count of the sheet's claims that are pending-late on the day. */
export function pendingLateCount(list: Person[], today: string | null): number {
  return list.reduce((n, p) => n + p.claims.filter((c) => pendingLate(c, today)).length, 0);
}

export function statusCount(list: Person[], status: ClaimStatus): number {
  return list.reduce((n, p) => n + p.claims.filter((c) => c.status === status).length, 0);
}
