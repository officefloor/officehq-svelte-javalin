<script lang="ts">
  // Counters for the loaded sheet, shown at all times. Each repeats a figure shown elsewhere and is
  // worked out by the same function: the status counts are the summary's, the totals the rollup's.
  import { people } from '../state/people.svelte';
  import { statusCounts } from '../state/claims.svelte';
  import { sheetDueTotal, sheetOverdueTotal } from '../state/rates.svelte';

  const byStatus = $derived(statusCounts());
</script>

<header data-testid="header">
  <span>People <strong data-testid="header-people-count">{people.list.length}</strong></span>
  {#each byStatus as s (s.status)}
    <span>{s.status} <strong data-testid="header-claims-{s.status}-count">{s.count}</strong></span>
  {/each}
  <span>Due-total <strong data-testid="header-due-total">{sheetDueTotal(people.list)}</strong></span>
  <span>Overdue-total <strong data-testid="header-overdue-total">{sheetOverdueTotal(people.list)}</strong></span>
</header>

<style>
  header {
    display: flex;
    flex-wrap: wrap;
    gap: 1rem;
  }
</style>
