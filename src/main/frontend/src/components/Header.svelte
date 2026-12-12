<script lang="ts">
  import { figure } from '../state/locale.svelte';
  // Counters for the loaded sheet, shown at all times. Each repeats a figure shown elsewhere and is
  // worked out by the same function: the status counts are the summary's, the totals the rollup's.
  import { people, isWatched } from '../state/people.svelte';
  import { statusCounts, reviewsAssignedTo } from '../state/claims.svelte';
  import { sheetDueTotal, sheetOverdueTotal, personDue, personOverdueTotal, leadCrewTotal, dueTotal } from '../state/rates.svelte';
  import { session } from '../state/session.svelte';

  const byStatus = $derived(statusCounts());
  // The REVIEW claims assigned to the signed-in user.
  const myReviews = $derived(reviewsAssignedTo(session.user));

  // The signed-in user's own person: the one whose name or an alias is the user's name, as names
  // are compared (ignoring case and surrounding spaces); none shows blank figures.
  const me = $derived.by(() => {
    const key = session.user.trim().toLowerCase();
    if (key === '') return undefined;
    const same = (name: string) => name.trim().toLowerCase() === key;
    return people.list.find((p) => same(p.name) || p.aliases.some(same));
  });
  // The due-totals of the people the signed-in user watches, added up (0.00 when watching no one).
  const watchedDue = $derived(dueTotal(people.list.filter(isWatched)));
</script>

<header data-testid="header">
  <span>People <strong data-testid="header-people-count">{people.list.length}</strong></span>
  {#each byStatus as s (s.status)}
    <span>{s.status} <strong data-testid="header-claims-{s.status}-count">{s.count}</strong></span>
  {/each}
  <span>Due-total <strong data-testid="header-due-total">{figure(sheetDueTotal(people.list))}</strong></span>
  <span>Overdue-total <strong data-testid="header-overdue-total">{figure(sheetOverdueTotal(people.list))}</strong></span>
  <span>My due-total <strong data-testid="my-due-total">{figure(me ? personDue(me) : '')}</strong></span>
  <span>My overdue-total <strong data-testid="my-overdue-total">{figure(me ? personOverdueTotal(me) : '')}</strong></span>
  <span>My crew due-total <strong data-testid="my-crew-due-total">{figure(me ? leadCrewTotal(me) : '')}</strong></span>
  <span>Watched due-total <strong data-testid="watched-due-total">{figure(watchedDue)}</strong></span>
  <span>My reviews <strong data-testid="my-reviews-count">{myReviews}</strong></span>
</header>

<style>
  header {
    display: flex;
    flex-wrap: wrap;
    gap: 1rem;
  }
</style>
