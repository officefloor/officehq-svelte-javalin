<script lang="ts">
  import { people, GRADES, gradeOn, retired, money } from '../people.svelte';
  import { periods, periodDue } from '../periods.svelte';
  import { personDue } from '../rates.svelte';
  import { session } from '../session.svelte';

  // Every claim status the summary counts; PENDING is listed though no claim takes it yet.
  const STATUSES = ['DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID'] as const;

  // Per grade: the people on it today (retired people excluded) and their due-totals added up,
  // skipping those with no rate — as the list and the sheet's due-total do.
  let byGrade = $derived(
    GRADES.map((g) => {
      const on = people.list.filter((p) => !retired(p) && gradeOn(p, session.today) === g);
      return { grade: g, count: on.length, due: on.reduce((sum, p) => sum + (personDue(p, session.today) ?? 0), 0) };
    }),
  );

  // Per period: its due-total, as the period list shows it.
  let byPeriod = $derived(periods.list.map((p) => ({ name: p.name, due: periodDue(p, people.list) })));

  // Per status: the count of the sheet's claims with that status.
  let byStatus = $derived(
    STATUSES.map((s) => ({ status: s, count: people.list.reduce((n, p) => n + p.claims.filter((c) => c.status === s).length, 0) })),
  );
</script>

<section data-testid="summary">
  <h2>Summary</h2>
  <table>
    <thead><tr><th>Grade</th><th>People</th><th>Due</th></tr></thead>
    <tbody>
      {#each byGrade as g (g.grade)}
        <tr>
          <td>{g.grade}</td>
          <td data-testid="summary-grade-{g.grade}-count">{g.count}</td>
          <td data-testid="summary-grade-{g.grade}-due-total">{money(g.due)}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <table>
    <thead><tr><th>Period</th><th>Due</th></tr></thead>
    <tbody>
      {#each byPeriod as p (p.name)}
        <tr><td>{p.name}</td><td data-testid="summary-period-{p.name}-due-total">{money(p.due)}</td></tr>
      {/each}
    </tbody>
  </table>
  <table>
    <thead><tr><th>Status</th><th>Claims</th></tr></thead>
    <tbody>
      {#each byStatus as s (s.status)}
        <tr><td>{s.status}</td><td data-testid="summary-status-{s.status}-count">{s.count}</td></tr>
      {/each}
    </tbody>
  </table>
</section>
