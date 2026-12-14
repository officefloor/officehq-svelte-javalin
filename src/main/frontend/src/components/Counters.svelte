<script lang="ts">
  import { money } from '../claims.svelte';
  import { sheetDueCents, sheetOverdue, statusCounts } from '../figures.svelte';
  import { people } from '../people.svelte';
  import { descendants } from '../consolidated.svelte';
  import { session } from '../session.svelte';

  /** Everyone on the sheet, retired people included. */
  const peopleCount = $derived(people.list.length);
  const statuses = $derived(statusCounts());
  const dueTotal = $derived(sheetDueCents());
  const overdueTotal = $derived(sheetOverdue().total);
  /** Over the sheet and all its descendants: each sheet's figures as that sheet shows them now,
   *  added up; while the screen is shown as of a date, the sheet's own as it stands too. */
  const asOf = $derived(session.asOf !== null);
  const consolidatedPeople = $derived((asOf ? descendants.own.people : peopleCount) + descendants.people);
  const consolidatedDue = $derived((asOf ? descendants.own.due : dueTotal) + descendants.due);
  const consolidatedOverdue = $derived((asOf ? descendants.own.overdue : overdueTotal) + descendants.overdue);
</script>

<header data-testid="header-counters">
  <span>People <strong data-testid="header-people-count">{peopleCount}</strong></span>
  {#each statuses as s (s.status)}
    <span>{s.status} <strong data-testid="header-claims-{s.status}-count">{s.count}</strong></span>
  {/each}
  <span>Due <strong data-testid="header-due-total">{money(dueTotal)}</strong></span>
  <span>Overdue <strong data-testid="header-overdue-total">{money(overdueTotal)}</strong></span>
</header>
<p data-testid="consolidated-figures">
  With its descendants:
  <span>People <strong data-testid="consolidated-people-count">{consolidatedPeople}</strong></span>
  <span>Due <strong data-testid="consolidated-due-total">{money(consolidatedDue)}</strong></span>
  <span>Overdue <strong data-testid="consolidated-overdue-total">{money(consolidatedOverdue)}</strong></span>
</p>
