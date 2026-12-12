<script lang="ts">
  import { figure } from '../state/locale.svelte';
  // The consolidated figures over the loaded sheet and all its descendants: its own figures as the
  // screen shows them (as it stands now while shown as of a date), plus its descendants' as each of those sheets shows them.
  import { people } from '../state/people.svelte';
  import { cents, money } from '../state/claims.svelte';
  import { sheetDueTotal, sheetOverdueTotal } from '../state/rates.svelte';
  import { descendants } from '../state/descendants.svelte';

  // While the screen shows the sheet as of a date, the sheet's own part is as it stands now.
  const below = $derived(descendants.sheet === people.sheet ? descendants.totals : null);
  const own = $derived(descendants.sheet === people.sheet ? descendants.own : null);
  const count = $derived((own ? own.people : people.list.length) + (below?.people ?? 0));
  const due = $derived(money(cents(own ? own.dueTotal : sheetDueTotal(people.list)) + cents(below?.dueTotal ?? '0.00')));
  const overdue = $derived(
    money(cents(own ? own.overdueTotal : sheetOverdueTotal(people.list)) + cents(below?.overdueTotal ?? '0.00')),
  );
</script>

<section data-testid="consolidated">
  <span>Consolidated people <strong data-testid="consolidated-people-count">{count}</strong></span>
  <span>Consolidated due-total <strong data-testid="consolidated-due-total">{figure(due)}</strong></span>
  <span>Consolidated overdue-total <strong data-testid="consolidated-overdue-total">{figure(overdue)}</strong></span>
</section>

<style>
  section {
    display: flex;
    flex-wrap: wrap;
    gap: 1rem;
  }
</style>
