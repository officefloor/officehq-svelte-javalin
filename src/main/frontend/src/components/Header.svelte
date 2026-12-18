<script lang="ts">
  import { money, type ClaimStatus } from '../api/claims';

  let { peopleCount, statuses, dueTotal, overdueTotal }: {
    /** Everyone on the sheet, retired people included. */
    peopleCount: number;
    /** The claims per status, as the summary counts them. */
    statuses: { status: ClaimStatus; count: number }[];
    /** The sheet's due-total in cents. */
    dueTotal: number;
    /** The sheet's overdue-total in cents. */
    overdueTotal: number;
  } = $props();
</script>

<header data-testid="header">
  <span>People <span data-testid="header-people-count">{peopleCount}</span></span>
  {#each statuses as s (s.status)}
    <span>{s.status} <span data-testid="header-claims-{s.status}-count">{s.count}</span></span>
  {/each}
  <span>Due <span data-testid="header-due-total">{money(dueTotal)}</span></span>
  <span>Overdue <span data-testid="header-overdue-total">{money(overdueTotal)}</span></span>
</header>

<style>
  header {
    display: flex;
    flex-wrap: wrap;
    gap: 1rem;
    padding: 0.5rem 0;
    border-bottom: 1px solid #ccc;
  }
</style>
