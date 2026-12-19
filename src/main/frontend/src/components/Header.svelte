<script lang="ts">
  import { fig } from '../state/locale.svelte';
  import { money, type ClaimStatus } from '../api/claims';
  import { dueText } from '../api/rates';

  let { peopleCount, statuses, dueTotal, overdueTotal, mine, myCrewDue, myReviews, watchedDue }: {
    /** Everyone on the sheet, retired people included. */
    peopleCount: number;
    /** The claims per status, as the summary counts them. */
    statuses: { status: ClaimStatus; count: number }[];
    /** The sheet's due-total in cents. */
    dueTotal: number;
    /** The sheet's overdue-total in cents. */
    overdueTotal: number;
    /** The signed-in user's own person's figures in cents (due null for n/a); null when no person
     *  on the sheet has the user's name or alias. */
    mine: { due: number | null; overdue: number } | null;
    /** The due-totals of the crews the user's own person leads, added up, in cents; null when they lead none. */
    myCrewDue: number | null;
    /** The REVIEW claims assigned to the signed-in user. */
    myReviews: number;
    /** The due-totals of the people the signed-in user watches, added up, in cents. */
    watchedDue: number;
  } = $props();
</script>

<header data-testid="header">
  <span>People <span data-testid="header-people-count">{peopleCount}</span></span>
  {#each statuses as s (s.status)}
    <span>{s.status} <span data-testid="header-claims-{s.status}-count">{s.count}</span></span>
  {/each}
  <span>Due <span data-testid="header-due-total">{fig(money(dueTotal))}</span></span>
  <span>Overdue <span data-testid="header-overdue-total">{fig(money(overdueTotal))}</span></span>
  <span>My due <span data-testid="my-due-total">{fig(mine ? dueText(mine.due) : '')}</span></span>
  <span>My overdue <span data-testid="my-overdue-total">{fig(mine ? money(mine.overdue) : '')}</span></span>
  <span>My crews due <span data-testid="my-crew-due-total">{fig(myCrewDue === null ? '' : money(myCrewDue))}</span></span>
  <span>My reviews <span data-testid="my-reviews-count">{myReviews}</span></span>
  <span>Watched due <span data-testid="watched-due-total">{fig(money(watchedDue))}</span></span>
</header>

<style>
  header {
    display: flex;
    flex-wrap: wrap;
    gap: 1rem;
    padding: 0.5rem 0;
    border-bottom: 1px solid #ccc;
  }
</style>
