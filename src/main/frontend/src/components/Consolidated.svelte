<script lang="ts">
  import { fig } from '../locale.svelte';
  import { cents, money, people, sheetDueCents, sheetOverdueCents } from '../people.svelte';

  // The sheet's own figures as its header shows them, plus every descendant sheet's (each as that
  // sheet shows them, added up by the server). A sheet with no children shows its own figures.
  // On a screen showing the sheet as of a date the server sends them with the sheet's own live
  // figures added in (withSelf): the consolidated figures are not dated.
  const own = $derived(!people.descendants.withSelf);
  const peopleCount = $derived((own ? people.list.length : 0) + people.descendants.people);
  const dueTotal = $derived(money((own ? sheetDueCents() : 0) + cents(people.descendants.dueTotal)));
  const overdueTotal = $derived(money((own ? sheetOverdueCents() : 0) + cents(people.descendants.overdueTotal)));
</script>

<section data-testid="consolidated">
  <h2>Consolidated (this sheet and its descendants)</h2>
  <span>People <strong data-testid="consolidated-people-count">{peopleCount}</strong></span>
  <span>Due total <strong data-testid="consolidated-due-total">{fig(dueTotal)}</strong></span>
  <span>Overdue total <strong data-testid="consolidated-overdue-total">{fig(overdueTotal)}</strong></span>
</section>
