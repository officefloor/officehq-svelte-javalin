<script lang="ts">
  import { figure } from '../locale.svelte';
  // The consolidated figures: the sheet's own (as its header shows them) plus those of all its descendants.
  import { people, GRADES } from '../people.svelte';
  import { gradeOn } from '../rates.svelte';
  import { session } from '../session.svelte';
  import { cents, money } from '../claims.svelte';
  import { dueTotalOf, sheetDueCents, sheetOverdue, statusCounts } from '../totals.svelte';
  import { descendants } from '../consolidated.svelte';

  // Viewed as of a date, the sheet's own figures (as its header shows them) and its descendants' are all as of that date.
  const below = $derived(descendants.figures);
  const peopleCount = $derived(people.list.length + below.people);
  const dueTotal = $derived(sheetDueCents() + cents(below.dueTotal));
  const overdueTotal = $derived(sheetOverdue().cents + cents(below.overdueTotal));

  // Per grade: the sheet's own due-totals of the people on it (retired left out, as its summary shows them)
  // plus the descendants'; per status: the sheet's own claims in it plus the descendants'.
  const byGrade = $derived(GRADES.map((g) => {
    const own = people.list
      .filter((p) => p.retiredFrom === null && gradeOn(p.grades, session.today) === g)
      .reduce((sum, p) => sum + (dueTotalOf(p) ?? 0), 0);
    return { grade: g, due: own + cents(below.gradeDueTotals[g] ?? '0.00') };
  }));
  const byStatus = $derived(statusCounts().map((s) => ({ status: s.status, count: s.count + (below.statusCounts[s.status] ?? 0) })));
</script>

<section data-testid="consolidated">
  <h2>Consolidated (this sheet and its descendants)</h2>
  <p>
    People <strong data-testid="consolidated-people-count">{peopleCount}</strong>
    Due total <strong data-testid="consolidated-due-total">{figure(money(dueTotal))}</strong>
    Overdue total <strong data-testid="consolidated-overdue-total">{figure(money(overdueTotal))}</strong>
  </p>
  <table>
    <thead><tr><th>Grade</th><th>Due total</th></tr></thead>
    <tbody>
      {#each byGrade as g (g.grade)}
        <tr>
          <td>{g.grade}</td>
          <td data-testid="consolidated-grade-{g.grade}-due-total">{figure(money(g.due))}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <table>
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
