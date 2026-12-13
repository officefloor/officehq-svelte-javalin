<script lang="ts">
  import { formatCents } from '../money';

  let {
    peopleCount,
    statuses,
    dueTotal,
    overdueTotal,
  }: {
    /** How many people are on the sheet, retired people included. */
    peopleCount: number;
    /** Per status: the count of claims with it (the summary's figures). */
    statuses: { status: string; count: number }[];
    /** The sheet's due-total in cents. */
    dueTotal: number;
    /** The sheet's overdue-total in cents. */
    overdueTotal: number;
  } = $props();
</script>

<header data-testid="header">
  <span>People <strong data-testid="header-people-count">{peopleCount}</strong></span>
  {#each statuses as s (s.status)}
    <span>{s.status} <strong data-testid="header-claims-{s.status}-count">{s.count}</strong></span>
  {/each}
  <span>Due <strong data-testid="header-due-total">{formatCents(dueTotal)}</strong></span>
  <span>Overdue <strong data-testid="header-overdue-total">{formatCents(overdueTotal)}</strong></span>
</header>
