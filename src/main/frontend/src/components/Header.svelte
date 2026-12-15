<script lang="ts">
  import { money, people, sheetDueCents, sheetOverdueCents, STATUSES, statusCount } from '../people.svelte';

  // The same figures the summary and the sheet's totals show, from the same functions.
  const peopleCount = $derived(people.list.length); // retired people included
  const byStatus = $derived(STATUSES.map((s) => ({ status: s, count: statusCount(s) })));
  const dueTotal = $derived(money(sheetDueCents()));
  const overdueTotal = $derived(money(sheetOverdueCents()));
</script>

<header data-testid="header">
  <span>People <strong data-testid="header-people-count">{peopleCount}</strong></span>
  {#each byStatus as s (s.status)}
    <span>{s.status} <strong data-testid="header-claims-{s.status}-count">{s.count}</strong></span>
  {/each}
  <span>Due total <strong data-testid="header-due-total">{dueTotal}</strong></span>
  <span>Overdue total <strong data-testid="header-overdue-total">{overdueTotal}</strong></span>
</header>
