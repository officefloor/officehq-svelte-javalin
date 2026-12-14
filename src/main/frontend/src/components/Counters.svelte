<script lang="ts">
  import { money } from '../claims.svelte';
  import { sheetDueCents, sheetOverdue, statusCounts } from '../figures.svelte';
  import { people } from '../people.svelte';

  /** Everyone on the sheet, retired people included. */
  const peopleCount = $derived(people.list.length);
  const statuses = $derived(statusCounts());
  const dueTotal = $derived(sheetDueCents());
  const overdueTotal = $derived(sheetOverdue().total);
</script>

<header data-testid="header-counters">
  <span>People <strong data-testid="header-people-count">{peopleCount}</strong></span>
  {#each statuses as s (s.status)}
    <span>{s.status} <strong data-testid="header-claims-{s.status}-count">{s.count}</strong></span>
  {/each}
  <span>Due <strong data-testid="header-due-total">{money(dueTotal)}</strong></span>
  <span>Overdue <strong data-testid="header-overdue-total">{money(overdueTotal)}</strong></span>
</header>
