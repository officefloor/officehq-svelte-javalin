<script lang="ts">
  import { figure } from '../locale.svelte';
  // The header counters: each repeats a figure shown elsewhere, drawn from the same helpers.
  import { people } from '../people.svelte';
  import { money, reviewsAssignedTo } from '../claims.svelte';
  import { session } from '../session.svelte';
  import { NA } from '../rates.svelte';
  import { crews, crewDueCents } from '../crews.svelte';
  import { dueTotalOf, myPerson, overdueFor, sheetDueCents, sheetOverdue, statusCounts } from '../totals.svelte';

  const byStatus = $derived(statusCounts());
  const dueTotal = $derived(sheetDueCents());
  const overdue = $derived(sheetOverdue());
  // The signed-in user's own figures, when a person on the sheet has their name (or alias).
  const me = $derived(myPerson());
  const myDue = $derived.by(() => {
    if (me === null) return '';
    const d = dueTotalOf(me);
    return d === null ? NA : money(d);
  });
  const myOverdue = $derived(me === null ? '' : money(overdueFor(me).cents));
  // The due-totals of the crews the user's person leads, added up; blank when they lead none.
  const myCrewDue = $derived.by(() => {
    if (me === null) return '';
    const led = crews.list.filter((k) => k.leadId === me.id);
    return led.length === 0 ? '' : money(led.reduce((sum, k) => sum + crewDueCents(k), 0));
  });
  // The due-totals of the people the signed-in user watches, added up (an n/a one skipped); 0.00 when none.
  const watchedDue = $derived(
    money(people.list.filter((p) => p.watched).reduce((sum, p) => sum + (dueTotalOf(p) ?? 0), 0))
  );
  // The REVIEW claims assigned to the signed-in user.
  const myReviews = $derived(reviewsAssignedTo(session.user));
</script>

<header data-testid="header">
  <span>People <strong data-testid="header-people-count">{people.list.length}</strong></span>
  {#each byStatus as s (s.status)}
    <span>{s.status} <strong data-testid="header-claims-{s.status}-count">{s.count}</strong></span>
  {/each}
  <span>Due total <strong data-testid="header-due-total">{figure(money(dueTotal))}</strong></span>
  <span>Overdue total <strong data-testid="header-overdue-total">{figure(money(overdue.cents))}</strong></span>
  <span>My due total <strong data-testid="my-due-total">{figure(myDue)}</strong></span>
  <span>My overdue total <strong data-testid="my-overdue-total">{figure(myOverdue)}</strong></span>
  <span>My crew due total <strong data-testid="my-crew-due-total">{figure(myCrewDue)}</strong></span>
  <span>Watched due total <strong data-testid="watched-due-total">{figure(watchedDue)}</strong></span>
  <span>My reviews <strong data-testid="my-reviews-count">{myReviews}</strong></span>
</header>

<style>
  header { display: flex; flex-wrap: wrap; gap: 1em; padding: 0.5em 0; border-bottom: 1px solid #ccc; }
</style>
