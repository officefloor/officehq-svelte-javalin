<script lang="ts">
  import { fig } from '../locale.svelte';
  import { session } from '../session.svelte';
  import { cents, gradeOn, money, people, personDueCents, retired, sheetDueCents, sheetOverdueCents, STATUSES, statusCount, type Grade } from '../people.svelte';

  const grades: Grade[] = ['A', 'B', 'C'];

  // The sheet's own figures as its header shows them, plus every descendant sheet's (each as that
  // sheet shows them, added up by the server). A sheet with no children shows its own figures.
  // On a screen showing the sheet as of a date the server sends them with the sheet's own live
  // figures added in (withSelf): the consolidated figures are not dated.
  const own = $derived(!people.descendants.withSelf);
  const peopleCount = $derived((own ? people.list.length : 0) + people.descendants.people);
  const dueTotal = $derived(money((own ? sheetDueCents() : 0) + cents(people.descendants.dueTotal)));
  const overdueTotal = $derived(money((own ? sheetOverdueCents() : 0) + cents(people.descendants.overdueTotal)));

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
