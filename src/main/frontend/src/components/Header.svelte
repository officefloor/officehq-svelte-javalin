<script lang="ts">
  import { fig } from '../locale.svelte';
  import { money, moneyOrNa, overdueCents, people, personDueCents, personNamed, sheetDueCents, sheetOverdueCents, STATUSES, statusCount } from '../people.svelte';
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
</header>
