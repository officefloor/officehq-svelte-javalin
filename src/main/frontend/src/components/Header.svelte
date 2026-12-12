<script lang="ts">
  import { people } from '../people.svelte';
  import { statusCounts, sheetDueTotal, sheetOverdue } from '../totals.svelte';

  // Counters repeating the sheet's figures: people (retired ones included), claims per status
  // (as the summary), and the due- and overdue-totals (as the rollup).
  const byStatus = $derived(statusCounts());
  const dueTotal = $derived(sheetDueTotal());
  const overdueTotal = $derived(sheetOverdue().total);
</script>

<header data-testid="header" class="counters">
  <span>People <strong data-testid="header-people-count">{people.list.length}</strong></span>
  {#each byStatus as s (s.status)}
    <span>{s.status} <strong data-testid="header-claims-{s.status}-count">{s.count}</strong></span>
  {/each}
  <span>Due total <strong data-testid="header-due-total">{dueTotal}</strong></span>
  <span>Overdue total <strong data-testid="header-overdue-total">{overdueTotal}</strong></span>
</header>

<style>
  .counters {
    display: flex;
    flex-wrap: wrap;
    gap: 1rem;
    padding: 0.5rem 0;
    border-bottom: 1px solid #ccc;
  }
</style>
