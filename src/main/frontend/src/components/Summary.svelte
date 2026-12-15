<script lang="ts">
  import { session } from '../session.svelte';
  import { gradeOn, money, people, periodDueCents, personDueCents, retired, type Grade } from '../people.svelte';

  const grades: Grade[] = ['A', 'B', 'C'];
  // PENDING is listed for completeness; no claim currently reaches it, so its count is 0.
  const statuses = ['DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID'] as const;

  // Per grade: the people not retired whose grade on the sheet's today is that grade, and their
  // due-totals added up (n/a skipped), the same figures their rows show.
  const byGrade = $derived(
    grades.map((g) => {
      const members = people.list.filter((p) => !retired(p) && gradeOn(p, session.today) === g);
      return {
        grade: g,
        count: members.length,
        due: money(members.reduce((sum, p) => sum + (personDueCents(p) ?? 0), 0)),
      };
    }),
  );

  // Per status: every claim on the sheet, retired people's included.
  const byStatus = $derived(
    statuses.map((s) => ({
      status: s,
      count: people.list.reduce((n, p) => n + p.claims.filter((c) => c.status === s).length, 0),
    })),
  );
</script>

<section data-testid="summary">
  <h2>Summary</h2>
  <table>
    <thead><tr><th>Grade</th><th>People</th><th>Due total</th></tr></thead>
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
    <thead><tr><th>Period</th><th>Due total</th></tr></thead>
    <tbody>
      {#each people.periods as p (p.name)}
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
</section>
