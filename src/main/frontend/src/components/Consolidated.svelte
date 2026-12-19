<script lang="ts">
  import { fig } from '../state/locale.svelte';
  import { money } from '../api/claims';

  let { peopleCount, dueTotal, overdueTotal }: {
    /** People on the sheet and on all its descendants. */
    peopleCount: number;
    /** The sheet's due-total and each descendant's, as each shows it, added up, in cents. */
    dueTotal: number;
    /** Likewise the overdue-totals, in cents. */
    overdueTotal: number;
  } = $props();
</script>

<section data-testid="consolidated">
  <span>Consolidated: people <span data-testid="consolidated-people-count">{peopleCount}</span></span>
  <span>due <span data-testid="consolidated-due-total">{fig(money(dueTotal))}</span></span>
  <span>overdue <span data-testid="consolidated-overdue-total">{fig(money(overdueTotal))}</span></span>
</section>

<style>
  section {
    display: flex;
    flex-wrap: wrap;
    gap: 1rem;
    padding: 0.25rem 0;
  }
</style>
