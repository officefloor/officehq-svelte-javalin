<script lang="ts">
  import { fig } from '../locale.svelte';
  import { people, money, cents } from '../people.svelte';
  import { session } from '../session.svelte';
  import { sheetDueCents, sheetOverdueCents } from '../totals';

  // The sheet and all its descendants: this sheet's own figures as the header shows them, plus
  // its descendants' (each as that sheet shows it), added up. With no children, its own figures.
  // As of a date, every sheet of the tree is taken as it stood then: the server's figures then include this sheet's own.
  let own = $derived(session.asOf === null ? people.list : []);
  let peopleCount = $derived(own.length + session.descendants.people);
  let dueTotal = $derived(money(sheetDueCents(own, session.today) + cents(session.descendants.dueTotal)));
  let overdueTotal = $derived(money(sheetOverdueCents(own, session.today) + cents(session.descendants.overdueTotal)));
</script>

<section data-testid="consolidated">
  <h2>Consolidated (this sheet and its descendants)</h2>
  <span>People <strong data-testid="consolidated-people-count">{peopleCount}</strong></span>
  <span>Due <strong data-testid="consolidated-due-total">{fig(dueTotal)}</strong></span>
  <span>Overdue <strong data-testid="consolidated-overdue-total">{fig(overdueTotal)}</strong></span>
</section>
