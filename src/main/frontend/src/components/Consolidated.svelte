<script lang="ts">
  import { fig } from '../locale.svelte';
  import { session } from '../session.svelte';
  import { people } from '../people.svelte';
  import { sheetDueCents, sheetOverdueCents, gradeDueCents, statusCounts } from '../totals.svelte';
  import { GRADES } from '../people.svelte';
  import { showHundredths } from '../rates.svelte';
  import { descendants, loadDescendants } from '../consolidated.svelte';

  // Every load of a sheet (including re-loading the same one) re-reads its descendants' figures.
  $effect(() => {
    void session.loadCount;
    loadDescendants(session.sheet).catch(() => {});
  });

  // The sheet's own figures, as its header shows them, plus its descendants'. Shown as of a date,
  // both are as of that date: the header's figures are, and the descendants' are read with it.
  const below = $derived(descendants.sheet === session.sheet ? descendants
    : { people: 0, dueCents: 0n, overdueCents: 0n, gradeDueCents: {} as Record<string, bigint>, statusCounts: {} as Record<string, number> });
  const own = $derived({ people: people.list.length, dueCents: sheetDueCents(), overdueCents: sheetOverdueCents().cents });
  const peopleCount = $derived(own.people + below.people);
  const dueTotal = $derived(showHundredths(own.dueCents + below.dueCents));
  const overdueTotal = $derived(showHundredths(own.overdueCents + below.overdueCents));
  // Per grade: the people on it today (retired left out), their due-totals added up over the tree.
  const byGrade = $derived(GRADES.map((grade) => ({
    grade, total: showHundredths(gradeDueCents(grade) + (below.gradeDueCents[grade] ?? 0n)),
  })));
  // Per status: how many claims over the tree have it.
  const byStatus = $derived(statusCounts().map(({ status, count }) => ({
    status, count: count + (below.statusCounts[status] ?? 0),
  })));
</script>

<section data-testid="consolidated">
  <p>
    Consolidated (this sheet and its descendants):
    people <strong data-testid="consolidated-people-count">{peopleCount}</strong>,
    due total <strong data-testid="consolidated-due-total">{fig(dueTotal)}</strong>,
    overdue total <strong data-testid="consolidated-overdue-total">{fig(overdueTotal)}</strong>
  </p>
  <table data-testid="consolidated-grades">
    <thead><tr><th>Grade</th><th>Due total</th></tr></thead>
    <tbody>
      {#each byGrade as g (g.grade)}
        <tr>
          <td>{g.grade}</td>
          <td data-testid="consolidated-grade-{g.grade}-due-total">{fig(g.total)}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <table data-testid="consolidated-statuses">
    <thead><tr><th>Status</th><th>Claims</th></tr></thead>
    <tbody>
      {#each byStatus as s (s.status)}
        <tr>
          <td>{s.status}</td>
          <td data-testid="consolidated-status-{s.status}-count">{s.count}</td>
        </tr>
      {/each}
    </tbody>
  </table>
</section>
