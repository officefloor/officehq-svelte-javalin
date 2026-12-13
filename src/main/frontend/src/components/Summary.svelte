<script lang="ts">
  import { formatCents } from '../money';

  let {
    grades,
    periods,
    statuses,
  }: {
    /** Per grade: the count of people on it today (retired left out), how many of them are active, and their due-totals in cents. */
    grades: { grade: string; count: number; active: number; dueTotal: number }[];
    /** Per period: its due-total in cents. */
    periods: { name: string; dueTotal: number }[];
    /** Per status: the count of claims with it. */
    statuses: { status: string; count: number }[];
  } = $props();
</script>

<section data-testid="summary">
  <h3>Summary</h3>
  <table>
    <thead><tr><th>Grade</th><th>People</th><th>Active</th><th>Due total</th></tr></thead>
    <tbody>
      {#each grades as g (g.grade)}
        <tr>
          <td>{g.grade}</td>
          <td data-testid="summary-grade-{g.grade}-count">{g.count}</td>
          <td data-testid="summary-grade-{g.grade}-active">{g.active}</td>
          <td data-testid="summary-grade-{g.grade}-due-total">{formatCents(g.dueTotal)}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <table>
    <thead><tr><th>Period</th><th>Due total</th></tr></thead>
    <tbody>
      {#each periods as p (p.name)}
        <tr>
          <td>{p.name}</td>
          <td data-testid="summary-period-{p.name}-due-total">{formatCents(p.dueTotal)}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <table>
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
