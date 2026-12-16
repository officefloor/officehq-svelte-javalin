<script lang="ts">
  import { people, money, cents } from '../people.svelte';
  import { session } from '../session.svelte';
  import { sheetDueCents, sheetOverdueCents } from '../totals';

  // The sheet and all its descendants: this sheet's own figures as the header shows them, plus
  // its descendants' (each as that sheet shows it), added up. With no children, its own figures.
  let peopleCount = $derived(people.list.length + session.descendants.people);
  let dueTotal = $derived(money(sheetDueCents(people.list, session.today) + cents(session.descendants.dueTotal)));
  let overdueTotal = $derived(money(sheetOverdueCents(people.list, session.today) + cents(session.descendants.overdueTotal)));
</script>

<section data-testid="consolidated">
  <h2>Consolidated (this sheet and its descendants)</h2>
  <span>People <strong data-testid="consolidated-people-count">{peopleCount}</strong></span>
  <span>Due <strong data-testid="consolidated-due-total">{dueTotal}</strong></span>
  <span>Overdue <strong data-testid="consolidated-overdue-total">{overdueTotal}</strong></span>
</section>
