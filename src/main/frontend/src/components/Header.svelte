<script lang="ts">
  import { formatCents, figure } from '../money';

  let {
    peopleCount,
    statuses,
    dueTotal,
    overdueTotal,
    mine,
    myCrewDue = '',
    watchedDue = '0.00',
    dashboard = { pending: '', review: '', overdue: '' },
    myReviews = 0,
  }: {
    /** How many people are on the sheet, retired people included. */
    peopleCount: number;
    /** Per status: the count of claims with it (the summary's figures). */
    statuses: { status: string; count: number }[];
    /** The sheet's due-total in cents. */
    dueTotal: number;
    /** The sheet's overdue-total in cents. */
    overdueTotal: number;
    /** The signed-in user's own due-total and overdue-total, shown as text ('' when not on the sheet). */
    mine: { dueTotal: string; overdueTotal: string };
    /** The due-totals of the crews the signed-in user's person leads, added up, as text ('' when none). */
    myCrewDue?: string;
    /** The due-totals of the people the signed-in user watches, added up, as text. */
    watchedDue?: string;
    /** The steward's dashboard counts as text: PENDING, REVIEW and overdue claims that count ('' for anyone not a steward). */
    dashboard?: { pending: string; review: string; overdue: string };
    /** How many REVIEW claims are assigned to the signed-in user. */
    myReviews?: number;
  } = $props();
</script>

<header data-testid="header">
  <span>People <strong data-testid="header-people-count">{peopleCount}</strong></span>
  {#each statuses as s (s.status)}
    <span>{s.status} <strong data-testid="header-claims-{s.status}-count">{s.count}</strong></span>
  {/each}
  <span>Due <strong data-testid="header-due-total">{figure(formatCents(dueTotal))}</strong></span>
  <span>Overdue <strong data-testid="header-overdue-total">{figure(formatCents(overdueTotal))}</strong></span>
  <span>My due <strong data-testid="my-due-total">{figure(mine.dueTotal)}</strong></span>
  <span>My overdue <strong data-testid="my-overdue-total">{figure(mine.overdueTotal)}</strong></span>
  <span>My crew due <strong data-testid="my-crew-due-total">{figure(myCrewDue)}</strong></span>
  <span>Watched due <strong data-testid="watched-due-total">{figure(watchedDue)}</strong></span>
  <span>My reviews <strong data-testid="my-reviews-count">{myReviews}</strong></span>
  <span data-testid="dash">
    Pending <strong data-testid="dash-pending-count">{dashboard.pending}</strong>
    Review <strong data-testid="dash-review-count">{dashboard.review}</strong>
    Overdue <strong data-testid="dash-overdue-count">{dashboard.overdue}</strong>
  </span>
</header>
