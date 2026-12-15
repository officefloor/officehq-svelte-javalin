<script lang="ts">
  // The summary panel: figures drawn from the same lists and helpers the screen shows, so they agree.
  import { people, GRADES } from '../people.svelte';
  import { money } from '../claims.svelte';
  import { periods, periodDueCents } from '../periods.svelte';
  import { gradeOn } from '../rates.svelte';
  import { session } from '../session.svelte';
  import { voidReasons } from '../voidReasons.svelte';
  import { dueTotalOf, isActive, statusCounts } from '../totals.svelte';

  // Per grade: the people (retired excluded) on it on the sheet's today, their due-totals added
  // up, skipping those that are n/a, and how many of them are active.
  const byGrade = $derived(GRADES.map((g) => {
    const on = people.list.filter((p) => p.retiredFrom === null && gradeOn(p.grades, session.today) === g);
    const due = on.reduce((sum, p) => sum + (dueTotalOf(p) ?? 0), 0);
    return { grade: g, count: on.length, due, active: on.filter(isActive).length };
  }));

  const byStatus = $derived(statusCounts());
</script>

<section data-testid="summary">
  <h2>Summary</h2>
  <table>
    <thead><tr><th>Grade</th><th>People</th><th>Due total</th><th>Active</th></tr></thead>
    <tbody>
      {#each byGrade as g (g.grade)}
        <tr>
          <td>{g.grade}</td>
          <td data-testid="summary-grade-{g.grade}-count">{g.count}</td>
          <td data-testid="summary-grade-{g.grade}-due-total">{money(g.due)}</td>
          <td data-testid="summary-grade-{g.grade}-active">{g.active}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <table>
    <thead><tr><th>Period</th><th>Due total</th></tr></thead>
    <tbody>
      {#each periods.list as p (p.id)}
        <tr>
          <td>{p.name}</td>
          <td data-testid="summary-period-{p.name}-due-total">{money(periodDueCents(p))}</td>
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
          <td data-testid="summary-status-{s.status}-count">{s.count}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <table>
    <thead><tr><th>Void reason</th><th>Claims</th></tr></thead>
    <tbody>
      {#each voidReasons.list as v (v.reason)}
        <tr>
          <td>{v.reason}</td>
          <td data-testid="summary-void-{v.reason}-count">{v.count}</td>
        </tr>
      {/each}
    </tbody>
  </table>
</section>
