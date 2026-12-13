<script lang="ts">
  import { session } from '../session.svelte';
  import { people } from '../people.svelte';
  import { sheetDueCents, sheetOverdueCents } from '../totals.svelte';
  import { showHundredths } from '../rates.svelte';
  import { descendants, loadDescendants } from '../consolidated.svelte';

  // Every load of a sheet (including re-loading the same one) re-reads its descendants' figures.
  $effect(() => {
    void session.loadCount;
    loadDescendants(session.sheet).catch(() => {});
  });

  // The sheet's own figures, as its header shows them, plus its descendants'.
  const below = $derived(descendants.sheet === session.sheet ? descendants : { people: 0, dueCents: 0n, overdueCents: 0n });
  const peopleCount = $derived(people.list.length + below.people);
  const dueTotal = $derived(showHundredths(sheetDueCents() + below.dueCents));
  const overdueTotal = $derived(showHundredths(sheetOverdueCents().cents + below.overdueCents));
</script>

<section data-testid="consolidated">
  <p>
    Consolidated (this sheet and its descendants):
    people <strong data-testid="consolidated-people-count">{peopleCount}</strong>,
    due total <strong data-testid="consolidated-due-total">{dueTotal}</strong>,
    overdue total <strong data-testid="consolidated-overdue-total">{overdueTotal}</strong>
  </p>
</section>
