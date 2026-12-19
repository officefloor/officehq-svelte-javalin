<script lang="ts">
  import { fig } from '../state/locale.svelte';
  import { money, STATUSES } from '../api/claims';

  const GRADES = ['A', 'B', 'C'] as const;

  let { peopleCount, dueTotal, overdueTotal, gradeDue, statusCounts }: {
    /** People on the sheet and on all its descendants. */
    peopleCount: number;
    /** The sheet's due-total and each descendant's, as each shows it, added up, in cents. */
    dueTotal: number;
    /** Likewise the overdue-totals, in cents. */
    overdueTotal: number;
    /** Per grade, the due-totals of its (not retired) people over the tree, in cents. */
    gradeDue: Record<string, number>;
    /** Per status, the count of claims in it over the tree. */
    statusCounts: Record<string, number>;
  } = $props();
</script>

<section data-testid="consolidated">
  <span>Consolidated: people <span data-testid="consolidated-people-count">{peopleCount}</span></span>
  <span>due <span data-testid="consolidated-due-total">{fig(money(dueTotal))}</span></span>
  <span>overdue <span data-testid="consolidated-overdue-total">{fig(money(overdueTotal))}</span></span>
  {#each GRADES as g (g)}
    <span>grade {g} due <span data-testid="consolidated-grade-{g}-due-total">{fig(money(gradeDue[g] ?? 0))}</span></span>
  {/each}
  {#each STATUSES as s (s)}
    <span>{s} <span data-testid="consolidated-status-{s}-count">{statusCounts[s] ?? 0}</span></span>
  {/each}
</section>

<style>
  section {
    display: flex;
    flex-wrap: wrap;
    gap: 1rem;
    padding: 0.25rem 0;
  }
</style>
