<script lang="ts">
  import { cents, money, people, sheetDueCents, sheetOverdueCents } from '../people.svelte';

  // The sheet's own figures as its header shows them, plus every descendant sheet's (each as that
  // sheet shows them, added up by the server). A sheet with no children shows its own figures.
  const peopleCount = $derived(people.list.length + people.descendants.people);
  const dueTotal = $derived(money(sheetDueCents() + cents(people.descendants.dueTotal)));
  const overdueTotal = $derived(money(sheetOverdueCents() + cents(people.descendants.overdueTotal)));
</script>

<section data-testid="consolidated">
  <h2>Consolidated (this sheet and its descendants)</h2>
  <span>People <strong data-testid="consolidated-people-count">{peopleCount}</strong></span>
  <span>Due total <strong data-testid="consolidated-due-total">{dueTotal}</strong></span>
  <span>Overdue total <strong data-testid="consolidated-overdue-total">{overdueTotal}</strong></span>
</section>
