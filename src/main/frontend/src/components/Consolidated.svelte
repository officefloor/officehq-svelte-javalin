<script lang="ts">
  import { figure } from '../locale.svelte';
  // The consolidated figures: the sheet's own (as its header shows them) plus those of all its descendants.
  import { people } from '../people.svelte';
  import { cents, money } from '../claims.svelte';
  import { sheetDueCents, sheetOverdue } from '../totals.svelte';
  import { descendants } from '../consolidated.svelte';
  import { asOf } from '../asof.svelte';

  const below = $derived(descendants.figures);
  // Viewed as of a date, the sheet's own figures are still those it shows now: consolidation is not dated.
  const own = $derived(asOf.date ? below.own : null);
  const peopleCount = $derived((own ? own.people : people.list.length) + below.people);
  const dueTotal = $derived((own ? cents(own.dueTotal) : sheetDueCents()) + cents(below.dueTotal));
  const overdueTotal = $derived((own ? cents(own.overdueTotal) : sheetOverdue().cents) + cents(below.overdueTotal));
</script>

<section data-testid="consolidated">
  <h2>Consolidated (this sheet and its descendants)</h2>
  <p>
    People <strong data-testid="consolidated-people-count">{peopleCount}</strong>
    Due total <strong data-testid="consolidated-due-total">{figure(money(dueTotal))}</strong>
    Overdue total <strong data-testid="consolidated-overdue-total">{figure(money(overdueTotal))}</strong>
  </p>
</section>
