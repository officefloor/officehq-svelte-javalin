<script lang="ts">
  import { money } from '../api/claims';
  import { GRADES, type Grade, type Person } from '../api/people';
  import type { Period } from '../api/periods';

  /** The statuses the summary counts claims by (PENDING is listed though no claim reaches it yet). */
  const STATUSES = ['DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID'] as const;

  let { people, periods, gradeToday, personDue, periodDue }: {
    /** Everyone on the sheet, retired or not, with their claims. */
    people: Person[];
    periods: Period[];
    /** The grade a person's row shows. */
    gradeToday: (p: Person) => Grade;
    /** A person's due-total in cents as their row shows it; null for n/a. */
    personDue: (p: Person) => number | null;
    /** A period's due-total in cents as its row shows it. */
    periodDue: (p: Period) => number;
  } = $props();

  // Per grade: the people on it today, retired people excluded, and their due-totals (n/a as none).
  let grades = $derived(GRADES.map((g) => {
    const on = people.filter((p) => p.retiredFrom === null && gradeToday(p) === g);
    return { grade: g, count: on.length, due: on.reduce((sum, p) => sum + (personDue(p) ?? 0), 0) };
  }));

  // Per status: every claim on the sheet with it.
  let statuses = $derived(STATUSES.map((s) => ({
    status: s,
    count: people.reduce((n, p) => n + p.claims.filter((c) => c.status === s).length, 0),
  })));
</script>

<section data-testid="summary">
  <h2>Summary</h2>
  <table>
    <thead><tr><th>Grade</th><th>People</th><th>Due</th></tr></thead>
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
  {#if periods.length > 0}
    <table>
      <thead><tr><th>Period</th><th>Due</th></tr></thead>
      <tbody>
        {#each periods as p (p.id)}
          <tr>
            <td>{p.name}</td>
            <td data-testid="summary-period-{p.name}-due-total">{money(periodDue(p))}</td>
          </tr>
        {/each}
      </tbody>
    </table>
  {/if}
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
