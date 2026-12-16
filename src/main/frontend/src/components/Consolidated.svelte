<script lang="ts">
  import { fig } from '../locale.svelte';
  import { session } from '../session.svelte';
  import { cents, distinctPeople, gradeOn, money, nameKey, openTotalCents, overdueCents, people, personCutCents, settledTotalCents, personDueCents, retired, STATUSES, statusCount, trimmedSum, type Grade } from '../people.svelte';

  // The sheet's grades, then any other grade a descendant sheet reports.
  const grades = $derived([
    ...people.grades,
    ...Object.keys(people.descendants.gradeDueTotals ?? {}).filter((g) => !people.grades.includes(g)),
  ]);

  // The sheet's own people, plus every descendant sheet's (each person's figures sent by the server).
  // On a screen showing the sheet as of a date the server sends them with the sheet's own live
  // figures added in (withSelf): the consolidated figures are not dated.
  // The due- and overdue-totals are trimmed once over every person of the tree; the people count
  // counts each person once, people whose names or aliases match being one.
  const own = $derived(!people.descendants.withSelf);
  const ownList = $derived(own ? people.list : []);
  const peopleCount = $derived(
    distinctPeople([
      ...ownList.map((p) => [nameKey(p.name), ...p.aliases.map(nameKey)]),
      ...(people.descendants.names ?? []),
    ]),
  );
  const dueTotal = $derived(
    money(
      trimmedSum([
        ...ownList.map(personDueCents).filter((c): c is number => c !== null && c !== undefined),
        ...(people.descendants.dues ?? []).map(cents),
      ]),
    ),
  );
  const overdueTotal = $derived(
    money(trimmedSum([...ownList.map(overdueCents), ...(people.descendants.overdues ?? []).map(cents)])),
  );

  // The settled-, open- and cut totals, likewise trimmed once over every person of the tree.
  const settledTotal = $derived(
    money(trimmedSum([...ownList.map(settledTotalCents), ...(people.descendants.settleds ?? []).map(cents)])),
  );
  const openTotal = $derived(
    money(trimmedSum([...ownList.map(openTotalCents), ...(people.descendants.opens ?? []).map(cents)])),
  );
  const cutTotal = $derived(
    money(trimmedSum([...ownList.map(personCutCents), ...(people.descendants.cuts ?? []).map(cents)])),
  );

  // Per grade: the sheet's own people not retired on that grade (as its summary shows them) plus
  // every descendant's, added up by the server.
  const byGrade = $derived(
    grades.map((g) => {
      const ownCents = own
        ? people.list
            .filter((p) => !retired(p) && gradeOn(p, session.today) === g)
            .reduce((sum, p) => sum + (personDueCents(p) ?? 0), 0)
        : 0;
      return { grade: g, due: money(ownCents + cents(people.descendants.gradeDueTotals?.[g] ?? '0.00')) };
    }),
  );
  // Per status: every claim on the sheet and its descendants, retired people's included.
  const byStatus = $derived(
    STATUSES.map((s) => ({ status: s, count: (own ? statusCount(s) : 0) + (people.descendants.statusCounts?.[s] ?? 0) })),
  );
</script>

<section data-testid="consolidated">
  <h2>Consolidated (this sheet and its descendants)</h2>
  <span>People <strong data-testid="consolidated-people-count">{peopleCount}</strong></span>
  <span>Due total <strong data-testid="consolidated-due-total">{fig(dueTotal)}</strong></span>
  <span>Overdue total <strong data-testid="consolidated-overdue-total">{fig(overdueTotal)}</strong></span>
  <span>Settled total <strong data-testid="consolidated-settled-total">{fig(settledTotal)}</strong></span>
  <span>Open total <strong data-testid="consolidated-open-total">{fig(openTotal)}</strong></span>
  <span>Cut total <strong data-testid="consolidated-cut-total">{fig(cutTotal)}</strong></span>
  <table>
    <tbody>
      {#each byGrade as g (g.grade)}
        <tr><th>Grade {g.grade}</th><td data-testid="consolidated-grade-{g.grade}-due-total">{fig(g.due)}</td></tr>
      {/each}
      {#each byStatus as s (s.status)}
        <tr><th>{s.status}</th><td data-testid="consolidated-status-{s.status}-count">{s.count}</td></tr>
      {/each}
    </tbody>
  </table>
</section>
