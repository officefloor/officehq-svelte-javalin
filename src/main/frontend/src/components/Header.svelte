<script lang="ts">
  import { people, money } from '../people.svelte';
  import { session } from '../session.svelte';
  import { STATUSES, sheetDueCents, sheetOverdueCents, statusCount } from '../totals';

  // Shown at all times: the sheet's people (retired included), its claims per status, and its totals.
  let peopleCount = $derived(people.list.length);
  let byStatus = $derived(STATUSES.map((s) => ({ status: s, count: statusCount(people.list, s) })));
  let dueTotal = $derived(money(sheetDueCents(people.list, session.today)));
  let overdueTotal = $derived(money(sheetOverdueCents(people.list, session.today)));
</script>

<header data-testid="header">
  <span>People <strong data-testid="header-people-count">{peopleCount}</strong></span>
  {#each byStatus as s (s.status)}
    <span>{s.status} <strong data-testid="header-claims-{s.status}-count">{s.count}</strong></span>
  {/each}
  <span>Due <strong data-testid="header-due-total">{dueTotal}</strong></span>
  <span>Overdue <strong data-testid="header-overdue-total">{overdueTotal}</strong></span>
</header>
