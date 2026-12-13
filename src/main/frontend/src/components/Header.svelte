<script lang="ts">
  import { fig } from '../locale.svelte';
  import { people } from '../people.svelte';
  import { statusCounts, sheetDueTotal, sheetOverdue, myFigures, myCrewDueTotal, stewardDashboard, myReviewsCount, watchedDueTotal } from '../totals.svelte';
  import { session } from '../session.svelte';
  import { isSteward } from '../settings.svelte';

  // Counters repeating the sheet's figures: people (retired ones included), claims per status
  // (as the summary), and the due- and overdue-totals (as the rollup).
  const byStatus = $derived(statusCounts());
  const dueTotal = $derived(sheetDueTotal());
  const overdueTotal = $derived(sheetOverdue().total);
  // The signed-in user's own figures, when a person on the sheet has their name (or alias).
  const mine = $derived(myFigures(session.user));
  // The due-totals of the crews that person leads, added up; nothing when they lead none.
  const myCrew = $derived(myCrewDueTotal(session.user));
  // The steward's dashboard, shown only to a user who is a steward (on the as-of date, when one is set).
  // How many REVIEW claims are assigned to the signed-in user.
  const myReviews = $derived(myReviewsCount(session.user));
  // The due-totals of the people the signed-in user watches, added up.
  const watched = $derived(watchedDueTotal());
  const dash = $derived(isSteward(session.user) ? stewardDashboard() : null);
</script>

<header data-testid="header" class="counters">
  <span>People <strong data-testid="header-people-count">{people.list.length}</strong></span>
  {#each byStatus as s (s.status)}
    <span>{s.status} <strong data-testid="header-claims-{s.status}-count">{s.count}</strong></span>
  {/each}
  <span>Due total <strong data-testid="header-due-total">{fig(dueTotal)}</strong></span>
  <span>Overdue total <strong data-testid="header-overdue-total">{fig(overdueTotal)}</strong></span>
  <span>My due <strong data-testid="my-due-total">{fig(mine?.due ?? '')}</strong></span>
  <span>My overdue <strong data-testid="my-overdue-total">{fig(mine?.overdue ?? '')}</strong></span>
  <span>My crews due <strong data-testid="my-crew-due-total">{fig(myCrew ?? '')}</strong></span>
  <span>My reviews <strong data-testid="my-reviews-count">{myReviews}</strong></span>
  <span>Watched due <strong data-testid="watched-due-total">{fig(watched)}</strong></span>
  <span>Pending <strong data-testid="dash-pending-count">{dash?.pending ?? ''}</strong></span>
  <span>In review <strong data-testid="dash-review-count">{dash?.review ?? ''}</strong></span>
  <span>Overdue <strong data-testid="dash-overdue-count">{dash?.overdue ?? ''}</strong></span>
</header>

<style>
  .counters {
    display: flex;
    flex-wrap: wrap;
    gap: 1rem;
    padding: 0.5rem 0;
    border-bottom: 1px solid #ccc;
  }
</style>
