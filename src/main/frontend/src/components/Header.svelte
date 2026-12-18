<script lang="ts">
  import { fig, showCents } from '../locale.svelte';
  import { formatCents } from '../money';
  import { statuses } from './Summary.svelte';

  // The header's counters: each repeats a figure shown elsewhere on the screen, taken from the
  // same values, so they always agree.
  let {
    peopleCount,
    statusCounts,
    dueTotal,
    overdueTotal,
    myDue,
    myOverdue,
    myCrewDue,
    myReviews,
    watchedDue,
  }: {
    peopleCount: number; // every person on the sheet, retired included
    statusCounts: Map<string, number>; // claims by status, as the summary counts them
    dueTotal: number; // the sheet's due-total, in cents
    overdueTotal: number; // the sheet's overdue-total, in cents
    myDue: string; // the signed-in user's own person's due-total, shown; '' with no such person
    myOverdue: string; // the signed-in user's own person's overdue-total, shown; '' with no such person
    myCrewDue: string; // the due-totals of the crews the user's person leads, added up, shown; '' when none
    myReviews: number; // the REVIEW claims assigned to the signed-in user
    watchedDue: number; // the due-totals of the people the signed-in user watches, added up, in cents
  } = $props();
</script>

<header data-testid="header">
  <span>People: <strong data-testid="header-people-count">{peopleCount}</strong></span>
  {#each statuses as s (s)}
    <span>{s}: <strong data-testid="header-claims-{s}-count">{statusCounts.get(s) ?? 0}</strong></span>
  {/each}
  <span>Due: <strong data-testid="header-due-total">{showCents(dueTotal)}</strong></span>
  <span>Overdue: <strong data-testid="header-overdue-total">{showCents(overdueTotal)}</strong></span>
  <span>My due: <strong data-testid="my-due-total">{fig(myDue)}</strong></span>
  <span>My overdue: <strong data-testid="my-overdue-total">{fig(myOverdue)}</strong></span>
  <span>My crews' due: <strong data-testid="my-crew-due-total">{fig(myCrewDue)}</strong></span>
  <span>My reviews: <strong data-testid="my-reviews-count">{myReviews}</strong></span>
  <span>Watched due: <strong data-testid="watched-due-total">{showCents(watchedDue)}</strong></span>
</header>

<style>
  header {
    display: flex;
    flex-wrap: wrap;
    gap: 1rem;
  }
</style>
