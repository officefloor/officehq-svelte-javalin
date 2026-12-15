<script lang="ts">
  import { fig } from '../locale.svelte';
  import { claims, money } from '../claims.svelte';
  import { gradeFigures, personDueCents, personOverdue, personSplit, sheetDueCents, sheetOverdue, statusCounts, trimmedSum } from '../figures.svelte';
  import { personCutCents } from '../pools.svelte';
  import { dueText } from '../rates.svelte';
  import { people, watches } from '../people.svelte';
  import { descendants, distinctPeople } from '../consolidated.svelte';
  import { session } from '../session.svelte';
  import { crews, crewDueCents } from '../crews.svelte';

  /** Everyone on the sheet, retired people included. */
  const peopleCount = $derived(people.list.length);
  const statuses = $derived(statusCounts());
  const dueTotal = $derived(sheetDueCents());
  const overdueTotal = $derived(sheetOverdue().total);
  /** The person on the sheet who has the signed-in user's name, by name or alias, as names are
   *  compared (without regard to case); null when there is none. */
  const me = $derived.by(() => {
    const user = session.user?.trim().toLowerCase();
    if (!user) return null;
    return people.list.find((p) => p.name.toLowerCase() === user
      || p.aliases.some((a) => a.toLowerCase() === user)) ?? null;
  });
  /** The due-totals of the crews led by a person with the signed-in user's name (by name or alias),
   *  added up; null when no such person leads a crew. */
  const myCrewDue = $derived.by(() => {
    const user = session.user?.trim().toLowerCase();
    if (!user) return null;
    const mine = new Set(people.list.filter((p) => p.name.toLowerCase() === user
      || p.aliases.some((a) => a.toLowerCase() === user)).map((p) => p.id));
    const led = crews.list.filter((w) => w.leadId !== null && mine.has(w.leadId));
    if (led.length === 0) return null;
    return led.reduce((sum, w) => sum + crewDueCents(w), 0);
  });
  /** The due-totals of the people the signed-in user watches, added up (n/a skipped; 0 when
   *  watching no one). */
  const watchedDue = $derived(
    people.list
      .filter((p) => watches.ids.includes(p.id))
      .reduce((sum, p) => sum + (personDueCents(p) ?? 0), 0),
  );
  /** How many REVIEW claims of the sheet are assigned to the signed-in user. */
  const myReviews = $derived.by(() => {
    const user = session.user?.trim();
    if (!user) return 0;
    return claims.list.filter((c) => c.status === 'REVIEW' && c.reviewAssigned === user).length;
  });
  /** Over the sheet and all its descendants (while the screen is shown as of a date, every sheet as
   *  it stood at the end of that date): each person counted once across the tree (names or aliases
   *  matching, as names are compared, are one person); the due- and overdue-totals are every
   *  person's figure over the tree, trimmed once over them all. */
  const consolidatedPeople = $derived(
    distinctPeople([...people.list.map((p) => [p.name, ...p.aliases]), ...descendants.personNames]),
  );
  const consolidatedDue = $derived(
    trimmedSum([
      ...people.list.map(personDueCents).filter((d): d is number => d !== null),
      ...descendants.personDues,
    ]),
  );
  const consolidatedOverdue = $derived(
    trimmedSum([...people.list.map((p) => personOverdue(p).total), ...descendants.personOverdues]),
  );
  /** The settled-, open- and cut totals: every person's figure over the tree, trimmed once over them all. */
  const ownSplits = $derived(people.list.map(personSplit));
  const consolidatedSettled = $derived(
    trimmedSum([...ownSplits.map((s) => s.settled), ...descendants.personSettleds]),
  );
  const consolidatedOpen = $derived(trimmedSum([...ownSplits.map((s) => s.open), ...descendants.personOpens]));
  const consolidatedCut = $derived(
    trimmedSum([...people.list.map((p) => Number(personCutCents(p.id))), ...descendants.personCuts]),
  );
  /** Per grade: the due-totals of the people on it (retired people left out), over the tree. */
  const consolidatedGrades = $derived(
    gradeFigures().map((g) => ({ grade: g.grade, due: g.due + (descendants.gradeDue[g.grade] ?? 0) })),
  );
  /** Per status: how many claims have it, over the tree. */
  const consolidatedStatuses = $derived(
    statuses.map((s) => ({ status: s.status, count: s.count + (descendants.statusCounts[s.status] ?? 0) })),
  );
</script>

<header data-testid="header-counters">
  <span>People <strong data-testid="header-people-count">{peopleCount}</strong></span>
  {#each statuses as s (s.status)}
    <span>{s.status} <strong data-testid="header-claims-{s.status}-count">{s.count}</strong></span>
  {/each}
  <span>Due <strong data-testid="header-due-total">{fig(money(dueTotal))}</strong></span>
  <span>Overdue <strong data-testid="header-overdue-total">{fig(money(overdueTotal))}</strong></span>
  <span>My due <strong data-testid="my-due-total">{fig(me ? dueText(personDueCents(me)) : '')}</strong></span>
  <span>My overdue <strong data-testid="my-overdue-total">{fig(me ? money(personOverdue(me).total) : '')}</strong></span>
  <span>My crew due <strong data-testid="my-crew-due-total">{fig(myCrewDue === null ? '' : money(myCrewDue))}</strong></span>
  <span>Watched due <strong data-testid="watched-due-total">{fig(money(watchedDue))}</strong></span>
  <span>My reviews <strong data-testid="my-reviews-count">{myReviews}</strong></span>
</header>
<p data-testid="consolidated-figures">
  With its descendants:
  <span>People <strong data-testid="consolidated-people-count">{consolidatedPeople}</strong></span>
  <span>Due <strong data-testid="consolidated-due-total">{fig(money(consolidatedDue))}</strong></span>
  <span>Overdue <strong data-testid="consolidated-overdue-total">{fig(money(consolidatedOverdue))}</strong></span>
  <span>Settled <strong data-testid="consolidated-settled-total">{fig(money(consolidatedSettled))}</strong></span>
  <span>Open <strong data-testid="consolidated-open-total">{fig(money(consolidatedOpen))}</strong></span>
  <span>Cut <strong data-testid="consolidated-cut-total">{fig(money(consolidatedCut))}</strong></span>
  {#each consolidatedGrades as g (g.grade)}
    <span>Grade {g.grade} due <strong data-testid="consolidated-grade-{g.grade}-due-total">{fig(money(g.due))}</strong></span>
  {/each}
  {#each consolidatedStatuses as s (s.status)}
    <span>{s.status} <strong data-testid="consolidated-status-{s.status}-count">{s.count}</strong></span>
  {/each}
</p>
