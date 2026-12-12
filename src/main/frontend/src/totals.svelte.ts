// The sheet-wide figures shown in more than one place (the header, the rollup, the summary),
// computed once here so every place that repeats one shows the same value.
import { people, liveClaims } from './people.svelte';
import { claims, claimsOf, type ClaimStatus } from './claims.svelte';
import { personDueCents, showDue, showHundredths, overdueOf } from './rates.svelte';

/** Every status the summary reports, in the order it shows them; one no claim has counts 0. */
export const STATUSES: ClaimStatus[] = ['DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID'];

/** Per status: how many claims on the sheet have it. */
export function statusCounts(): { status: ClaimStatus; count: number }[] {
  return STATUSES.map((status) => ({ status, count: claims.list.filter((c) => c.status === status).length }));
}

/** Everyone's due-total added up; a person whose due-total is n/a is skipped. */
export function sheetDueTotal(): string {
  let cents = 0n;
  for (const p of people.list) {
    cents += personDueCents(liveClaims(p, claimsOf(p.id)), p) ?? 0n;
  }
  return showDue(cents);
}

/** Everyone's overdue claims that count, and their dues added up. */
export function sheetOverdue(): { count: number; total: string } {
  let count = 0;
  let cents = 0n;
  for (const p of people.list) {
    const o = overdueOf(liveClaims(p, claimsOf(p.id)), p);
    count += o.count;
    cents += o.cents;
  }
  return { count, total: showHundredths(cents) };
}
