<script lang="ts">
  import { fig } from '../locale.svelte';
  import { people, money, watchedBy } from '../people.svelte';
  import { session } from '../session.svelte';
  import { personDue, overdueCents } from '../rates.svelte';
  import { crews, crewDueCents } from '../crews.svelte';
  import { STATUSES, sheetDueCents, sheetOverdueCents, statusCount } from '../totals';

  // Shown at all times: the sheet's people (retired included), its claims per status, and its totals.
  let peopleCount = $derived(people.list.length);
  let byStatus = $derived(STATUSES.map((s) => ({ status: s, count: statusCount(people.list, s) })));
  let dueTotal = $derived(money(sheetDueCents(people.list, session.today)));
  let overdueTotal = $derived(money(sheetOverdueCents(people.list, session.today)));

  // The signed-in user's own figures: those of the person whose name or alias is the user's name,
  // as names are compared (surrounding spaces and case ignored); nothing when there is none.
  const nameKey = (n: string) => n.trim().toLowerCase();
  let me = $derived.by(() => {
    const user = session.user === null ? '' : nameKey(session.user);
    if (user === '') return undefined;
    return people.list.find((p) => nameKey(p.name) === user || p.aliases.some((a) => nameKey(a) === user));
  });
  let myDue = $derived.by(() => {
    if (!me) return '';
    const d = personDue(me, session.today);
    return d === null ? 'n/a' : money(d);
  });
  let myOverdue = $derived(me ? money(overdueCents(me, session.today)) : '');
  // The sheet's REVIEW claims assigned to the signed-in user, as names are compared.
  let myReviews = $derived.by(() => {
    const user = session.user === null ? '' : nameKey(session.user);
    if (user === '') return 0;
    return people.list.reduce((n, p) => n + p.claims.filter((c) => c.status === 'REVIEW'
      && c.reviewAssignee != null && nameKey(c.reviewAssignee) === user).length, 0);
  });
  // The due-totals of the crews that person leads, added up; nothing when they lead none.
  let myCrewDue = $derived.by(() => {
    if (!me) return '';
    const led = crews.list.filter((c) => c.leadId === me.id);
    if (led.length === 0) return '';
    return money(led.reduce((sum, c) => sum + crewDueCents(c, session.today), 0));
  });
  // The due-totals of the people the signed-in user watches, added up (n/a skipped); 0.00 when none.
  let watchedDue = $derived(money(people.list
    .filter((p) => watchedBy(p, session.user))
    .reduce((sum, p) => sum + (personDue(p, session.today) ?? 0), 0)));
</script>

<header data-testid="header">
  <span>People <strong data-testid="header-people-count">{peopleCount}</strong></span>
  {#each byStatus as s (s.status)}
    <span>{s.status} <strong data-testid="header-claims-{s.status}-count">{s.count}</strong></span>
  {/each}
  <span>Due <strong data-testid="header-due-total">{fig(dueTotal)}</strong></span>
  <span>Overdue <strong data-testid="header-overdue-total">{fig(overdueTotal)}</strong></span>
  <span>Mine due <strong data-testid="my-due-total">{fig(myDue)}</strong></span>
  <span>Mine overdue <strong data-testid="my-overdue-total">{fig(myOverdue)}</strong></span>
  <span>Crew due <strong data-testid="my-crew-due-total">{fig(myCrewDue)}</strong></span>
  <span>Watched due <strong data-testid="watched-due-total">{fig(watchedDue)}</strong></span>
  <span>My reviews <strong data-testid="my-reviews-count">{myReviews}</strong></span>
</header>
