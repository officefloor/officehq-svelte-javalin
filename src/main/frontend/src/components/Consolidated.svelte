<script lang="ts">
  import { fig } from '../locale.svelte';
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
  // Shown as of a date, the sheet's own part is its live figures as the store reports them.
  const below = $derived(descendants.sheet === session.sheet ? descendants : { people: 0, dueCents: 0n, overdueCents: 0n, self: null });
  const own = $derived(session.asOf && below.self
    ? below.self
    : { people: people.list.length, dueCents: sheetDueCents(), overdueCents: sheetOverdueCents().cents });
  const peopleCount = $derived(own.people + below.people);
  const dueTotal = $derived(showHundredths(own.dueCents + below.dueCents));
  const overdueTotal = $derived(showHundredths(own.overdueCents + below.overdueCents));
</script>

<section data-testid="consolidated">
  <p>
    Consolidated (this sheet and its descendants):
    people <strong data-testid="consolidated-people-count">{peopleCount}</strong>,
    due total <strong data-testid="consolidated-due-total">{fig(dueTotal)}</strong>,
    overdue total <strong data-testid="consolidated-overdue-total">{fig(overdueTotal)}</strong>
  </p>
</section>
