<script lang="ts">
  import { people, liveClaims, gradeOf, GRADES } from '../people.svelte';
  import { claims, claimsOf } from '../claims.svelte';
  import { periods, periodDueCents } from '../periods.svelte';
  import { personDueCents, showDue } from '../rates.svelte';

  // Every status the summary reports, in the order it shows them; one no claim has counts 0.
  const STATUSES = ['DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID'] as const;

  // Per grade: the people on it today (retired people left out) and their due-totals added up,
  // the same figures as their rows (a due-total that is n/a adds nothing).
  const byGrade = $derived(
    GRADES.map((grade) => {
      let count = 0;
      let cents = 0n;
      for (const p of people.list) {
        if (p.retiredFrom !== null || gradeOf(p) !== grade) continue;
        count += 1;
        cents += personDueCents(liveClaims(p, claimsOf(p.id)), p) ?? 0n;
      }
      return { grade, count, total: showDue(cents) };
    }),
  );

  // Per status: how many claims on the sheet have it.
  const byStatus = $derived(
    STATUSES.map((status) => ({ status, count: claims.list.filter((c) => c.status === status).length })),
  );
</script>

<section data-testid="summary">
  <h2>Summary</h2>
  <table data-testid="summary-grades">
    <thead><tr><th>Grade</th><th>People</th><th>Due total</th></tr></thead>
    <tbody>
      {#each byGrade as g (g.grade)}
        <tr>
          <td>{g.grade}</td>
          <td data-testid="summary-grade-{g.grade}-count">{g.count}</td>
          <td data-testid="summary-grade-{g.grade}-due-total">{g.total}</td>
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
          <td data-testid="summary-period-{p.name}-due-total">{showDue(periodDueCents(p))}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <table data-testid="summary-statuses">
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
