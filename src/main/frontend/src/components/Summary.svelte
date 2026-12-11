<script lang="ts">
  import { formatCents, type Claim } from '../api/claims';
  import { GRADES, gradeOn, type Grade, type Person } from '../api/people';
  import type { Period } from '../api/periods';

  // The sheet's summary: per grade, the people on it today (retired people excluded) and their
  // due-totals added up; per period, its due-total; per status, how many claims have it. Every
  // figure comes from the same workings as the list, passed in by the parent.
  let {
    people,
    claims,
    periods,
    today,
    personDue,
    periodDue,
  }: {
    people: Person[];
    claims: Claim[];
    periods: Period[];
    today: string;
    /** A person's due-total in cents, as the list shows it; null for n/a. */
    personDue: (person: Person) => number | null;
    /** A period's due-total in cents, as the list shows it. */
    periodDue: (period: Period) => number;
  } = $props();

  // Every status the summary counts; one no claim has shows 0.
  const STATUSES = ['DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID'];

  const byGrade = $derived.by(() => {
    const by = new Map<Grade, { count: number; cents: number }>(GRADES.map((g) => [g, { count: 0, cents: 0 }]));
    for (const person of people) {
      if (person.retiredFrom !== null) continue;
      const entry = by.get(gradeOn(person, today));
      if (!entry) continue;
      entry.count += 1;
      entry.cents += personDue(person) ?? 0;
    }
    return by;
  });

  const byStatus = $derived.by(() => {
    const by = new Map<string, number>(STATUSES.map((s) => [s, 0]));
    for (const claim of claims) by.set(claim.status, (by.get(claim.status) ?? 0) + 1);
    return by;
  });

  const sortedPeriods = $derived([...periods].sort((a, b) => a.from.localeCompare(b.from)));
</script>

<section data-testid="summary">
  <h3>Summary</h3>
  <table>
    <thead><tr><th>Grade</th><th>People</th><th>Due</th></tr></thead>
    <tbody>
      {#each GRADES as g (g)}
        <tr>
          <td>{g}</td>
          <td data-testid="summary-grade-{g}-count">{byGrade.get(g)?.count ?? 0}</td>
          <td data-testid="summary-grade-{g}-due-total">{formatCents(byGrade.get(g)?.cents ?? 0)}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <table>
    <thead><tr><th>Period</th><th>Due</th></tr></thead>
    <tbody>
      {#each sortedPeriods as p (p.id)}
        <tr>
          <td>{p.name}</td>
          <td data-testid="summary-period-{p.name}-due-total">{formatCents(periodDue(p))}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <table>
    <thead><tr><th>Status</th><th>Claims</th></tr></thead>
    <tbody>
      {#each STATUSES as s (s)}
        <tr>
          <td>{s}</td>
          <td data-testid="summary-status-{s}-count">{byStatus.get(s) ?? 0}</td>
        </tr>
      {/each}
    </tbody>
  </table>
</section>
