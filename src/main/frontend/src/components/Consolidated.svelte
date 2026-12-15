<script lang="ts">
  // The consolidated figures: the sheet's own (as its header shows them) plus those of all its descendants.
  import { people } from '../people.svelte';
  import { cents, money } from '../claims.svelte';
  import { sheetDueCents, sheetOverdue } from '../totals.svelte';
  import { descendants } from '../consolidated.svelte';

  const below = $derived(descendants.figures);
  const peopleCount = $derived(people.list.length + below.people);
  const dueTotal = $derived(sheetDueCents() + cents(below.dueTotal));
  const overdueTotal = $derived(sheetOverdue().cents + cents(below.overdueTotal));
</script>

<section data-testid="consolidated">
  <h2>Consolidated (this sheet and its descendants)</h2>
  <p>
    People <strong data-testid="consolidated-people-count">{peopleCount}</strong>
    Due total <strong data-testid="consolidated-due-total">{money(dueTotal)}</strong>
    Overdue total <strong data-testid="consolidated-overdue-total">{money(overdueTotal)}</strong>
  </p>
</section>
