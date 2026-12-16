<script lang="ts">
  import { fig } from '../locale.svelte';
  import { crewDueCents, money, moneyOrNa, overdueCents, people, personDueCents, personNamed, reviewsAssignedTo, sheetDueCents, sheetOverdueCents, STATUSES, statusCount, watchedDueCents } from '../people.svelte';
  import { session } from '../session.svelte';

  // The same figures the summary and the sheet's totals show, from the same functions.
  const peopleCount = $derived(people.list.length); // retired people included
  const byStatus = $derived(STATUSES.map((s) => ({ status: s, count: statusCount(s) })));
  const dueTotal = $derived(money(sheetDueCents()));
  const overdueTotal = $derived(money(sheetOverdueCents()));
  // The signed-in user's own figures: those of the person with their name or alias, if any.
  const me = $derived(personNamed(session.user));
  const myDueTotal = $derived(me ? moneyOrNa(personDueCents(me)) : '');
  const myOverdueTotal = $derived(me ? money(overdueCents(me)) : '');
  // The due-totals of the crews that person leads, added up; nothing when they lead none.
  // How many REVIEW claims are assigned to the signed-in user.
  const myReviews = $derived(reviewsAssignedTo(session.user));
  const myCrews = $derived(me ? people.crews.filter((c) => c.leadId === me.id) : []);
  const myCrewDueTotal = $derived(
    myCrews.length > 0 ? money(myCrews.reduce((sum, c) => sum + crewDueCents(c), 0)) : '',
  );
  // The due-totals of the people the signed-in user watches, added up.
  const watchedDueTotal = $derived(money(watchedDueCents()));
</script>

<header data-testid="header">
  <span>People <strong data-testid="header-people-count">{peopleCount}</strong></span>
  {#each byStatus as s (s.status)}
    <span>{s.status} <strong data-testid="header-claims-{s.status}-count">{s.count}</strong></span>
  {/each}
  <span>Due total <strong data-testid="header-due-total">{fig(dueTotal)}</strong></span>
  <span>Overdue total <strong data-testid="header-overdue-total">{fig(overdueTotal)}</strong></span>
  <span>My due total <strong data-testid="my-due-total">{fig(myDueTotal)}</strong></span>
  <span>My overdue total <strong data-testid="my-overdue-total">{fig(myOverdueTotal)}</strong></span>
  <span>My crew due total <strong data-testid="my-crew-due-total">{fig(myCrewDueTotal)}</strong></span>
  <span>Watched due total <strong data-testid="watched-due-total">{fig(watchedDueTotal)}</strong></span>
  <span>My reviews <strong data-testid="my-reviews-count">{myReviews}</strong></span>
</header>
