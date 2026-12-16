// The sheet-wide figures, computed one way for every place that shows them (the header, the
// rollup and the summary), so each repetition always equals the figure it repeats.
import type { ClaimStatus, Person } from './people.svelte';
import { personDue, overdueCents } from './rates.svelte';

/** Every claim status, in the order the screen lists them. */
export const STATUSES: ClaimStatus[] = ['DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID'];

/** The sheet's due-total, in cents: everyone's due-total added up, skipping those with no rate. */
export function sheetDueCents(list: Person[], today: string | null): number {
  return list.reduce((sum, p) => sum + (personDue(p, today) ?? 0), 0);
}

/** The sheet's overdue-total, in cents: everyone's counted overdue claims' dues. */
export function sheetOverdueCents(list: Person[], today: string | null): number {
  return list.reduce((sum, p) => sum + overdueCents(p, today), 0);
}

/** The count of the sheet's claims with the status. */
export function statusCount(list: Person[], status: ClaimStatus): number {
  return list.reduce((n, p) => n + p.claims.filter((c) => c.status === status).length, 0);
}
