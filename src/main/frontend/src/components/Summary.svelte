<script lang="ts">
  import { claims, money } from '../claims.svelte';
  import { gradeNow, periodDueCents, personDueCents } from '../figures.svelte';
  import { GRADES, isRetired, people } from '../people.svelte';
  import { periods } from '../periods.svelte';

  /** Every status a claim is shown with; one no claim has counts 0. */
  const STATUSES = ['DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID'] as const;

  /** Per grade: the people not retired on it today, and their due-totals added up (n/a skipped). */
  const grades = $derived(
    GRADES.map((grade) => {
      const on = people.list.filter((p) => !isRetired(p) && gradeNow(p) === grade);
      return { grade, count: on.length, due: on.reduce((sum, p) => sum + (personDueCents(p) ?? 0), 0) };
    }),
  );

  /** Per status: how many of the sheet's claims have it. */
  const statuses = $derived(
    STATUSES.map((status) => ({ status, count: claims.list.filter((c) => c.status === status).length })),
  );
</script>

<section data-testid="summary">
  <h3>Summary</h3>
  <table data-testid="summary-grades">
    <thead><tr><th>Grade</th><th>People</th><th>Due total</th></tr></thead>
    <tbody>
      {#each grades as g (g.grade)}
        <tr>
          <td>{g.grade}</td>
          <td data-testid="summary-grade-{g.grade}-count">{g.count}</td>
          <td data-testid="summary-grade-{g.grade}-due-total">{money(g.due)}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <table data-testid="summary-periods">
    <thead><tr><th>Period</th><th>Due total</th></tr></thead>
    <tbody>
      {#each periods.list as p (p.id)}
        <tr>
          <td>{p.name}</td>
          <td data-testid="summary-period-{p.name}-due-total">{money(periodDueCents(p, people.list))}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <table data-testid="summary-statuses">
    <thead><tr><th>Status</th><th>Claims</th></tr></thead>
    <tbody>
      {#each statuses as s (s.status)}
        <tr>
          <td>{s.status}</td>
          <td data-testid="summary-status-{s.status}-count">{s.count}</td>
        </tr>
      {/each}
    </tbody>
  </table>
</section>
