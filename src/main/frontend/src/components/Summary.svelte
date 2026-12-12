<script lang="ts">
  // The sheet's figures gathered by grade, period and status, worked out from the same state and
  // functions the lists use, so every figure agrees with them.
  import { people, isRetired, GRADES } from '../state/people.svelte';
  import { claims } from '../state/claims.svelte';
  import { periods, periodDue } from '../state/periods.svelte';
  import { dueTotal } from '../state/rates.svelte';
  import { gradeNow } from '../state/grades';

  const STATUSES = ['DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID'] as const;

  // Per grade: the people on it today, retired people left out.
  const byGrade = $derived(
    GRADES.map((grade) => {
      const onGrade = people.list.filter((p) => !isRetired(p) && gradeNow(p) === grade);
      return { grade, count: onGrade.length, due: dueTotal(onGrade) };
    }),
  );

  const byStatus = $derived(
    STATUSES.map((status) => ({
      status,
      count: claims.list.filter((c) => (c.status as string) === status).length,
    })),
  );
</script>

<section data-testid="summary">
  <h2>Summary</h2>
  <table>
    <thead><tr><th>Grade</th><th>People</th><th>Due-total</th></tr></thead>
    <tbody>
      {#each byGrade as g (g.grade)}
        <tr>
          <td>{g.grade}</td>
          <td data-testid="summary-grade-{g.grade}-count">{g.count}</td>
          <td data-testid="summary-grade-{g.grade}-due-total">{g.due}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <table>
    <thead><tr><th>Period</th><th>Due-total</th></tr></thead>
    <tbody>
      {#each periods.list as p (p.name)}
        <tr>
          <td>{p.name}</td>
          <td data-testid="summary-period-{p.name}-due-total">{periodDue(p, people.list)}</td>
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
</section>
