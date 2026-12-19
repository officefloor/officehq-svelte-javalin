<script lang="ts">
  import { fig } from '../state/locale.svelte';
  import { money, STATUSES } from '../api/claims';

  import { gradeCodes } from '../state/grades.svelte';

  let { peopleCount, dueTotal, overdueTotal, settledTotal, openTotal, cutTotal, gradeDue, statusCounts }: {
    /** People on the sheet and on all its descendants, each counted once (matching names or aliases are one). */
    peopleCount: number;
    /** Every person's due figure over the tree, trimmed once (the single highest and lowest left out
     *  when three or more have one), in cents. */
    dueTotal: number;
    /** Likewise the overdue figures, in cents. */
    overdueTotal: number;
    /** Likewise the settled-, open- and cut figures, in cents. */
    settledTotal: number;
    openTotal: number;
    cutTotal: number;
    /** Per grade, the due-totals of its (not retired) people over the tree, in cents. */
    gradeDue: Record<string, number>;
    /** Per status, the count of claims in it over the tree. */
    statusCounts: Record<string, number>;
  } = $props();

  // The sheet's grades, then any other grade a sheet in the tree has.
  let grades = $derived([...gradeCodes(), ...Object.keys(gradeDue).filter((g) => !gradeCodes().includes(g))]);
</script>

<section data-testid="consolidated">
  <span>Consolidated: people <span data-testid="consolidated-people-count">{peopleCount}</span></span>
  <span>due <span data-testid="consolidated-due-total">{fig(money(dueTotal))}</span></span>
  <span>overdue <span data-testid="consolidated-overdue-total">{fig(money(overdueTotal))}</span></span>
  <span>settled <span data-testid="consolidated-settled-total">{fig(money(settledTotal))}</span></span>
  <span>open <span data-testid="consolidated-open-total">{fig(money(openTotal))}</span></span>
  <span>cuts <span data-testid="consolidated-cut-total">{fig(money(cutTotal))}</span></span>
  {#each grades as g (g)}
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
