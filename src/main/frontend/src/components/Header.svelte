<script lang="ts">
  import { fig } from '../locale.svelte';
  import { people, money } from '../people.svelte';
  import { session } from '../session.svelte';
  import { personDue, overdueCents } from '../rates.svelte';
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
</header>
