<script lang="ts">
  // The header counters: each repeats a figure shown elsewhere, drawn from the same helpers.
  import { people } from '../people.svelte';
  import { money } from '../claims.svelte';
  import { sheetDueCents, sheetOverdue, statusCounts } from '../totals.svelte';

  const byStatus = $derived(statusCounts());
  const dueTotal = $derived(sheetDueCents());
  const overdue = $derived(sheetOverdue());
</script>

<header data-testid="header">
  <span>People <strong data-testid="header-people-count">{people.list.length}</strong></span>
  {#each byStatus as s (s.status)}
    <span>{s.status} <strong data-testid="header-claims-{s.status}-count">{s.count}</strong></span>
  {/each}
  <span>Due total <strong data-testid="header-due-total">{money(dueTotal)}</strong></span>
  <span>Overdue total <strong data-testid="header-overdue-total">{money(overdue.cents)}</strong></span>
</header>

<style>
  header { display: flex; flex-wrap: wrap; gap: 1em; padding: 0.5em 0; border-bottom: 1px solid #ccc; }
</style>
