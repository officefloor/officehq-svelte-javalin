<script lang="ts" module>
  // Every claim status, in the order the summary and the header list them.
  export const statuses = ['DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID'];
</script>

<script lang="ts">
  import { formatCents } from '../money';
  import { grades, type Grade } from './Rates.svelte';
  import type { Period } from './Periods.svelte';

  // The summary panel: figures taken from the same values the list shows, so they always agree.
  let {
    gradeRows,
    periods,
    dueByPeriod,
    statusCounts,
    tagDues,
    monthDues,
    voidCounts,
  }: {
    gradeRows: { grade: Grade | undefined; due: number | null; active: boolean }[]; // each person not retired: grade today, due-total and whether active
    periods: Period[];
    dueByPeriod: Map<number, number>;
    statusCounts: Map<string, number>; // claims by status
    tagDues: [string, number][]; // every tag ever used on the sheet, sorted, with its due-total in cents
    monthDues: [string, number][]; // every month (yyyy-mm) a claim on the sheet is dated in, sorted, with its due-total in cents
    voidCounts: Map<string, number>; // per reason on the sheet's list, in its order, the count of VOID claims voided with it
  } = $props();

  const byGrade = $derived.by(() => {
    const by = new Map<Grade, { count: number; due: number; active: number }>(grades.map((g) => [g, { count: 0, due: 0, active: 0 }]));
    for (const row of gradeRows) {
      const acc = row.grade === undefined ? undefined : by.get(row.grade);
      if (!acc) continue;
      acc.count++;
      acc.due += row.due ?? 0;
      if (row.active) acc.active++;
    }
    return by;
  });
</script>

<section data-testid="summary">
  <h2>Summary</h2>
  <table>
    <thead><tr><th>Grade</th><th>People</th><th>Due</th><th>Active</th></tr></thead>
    <tbody>
      {#each grades as g (g)}
        <tr>
          <td>{g}</td>
          <td data-testid="summary-grade-{g}-count">{byGrade.get(g)?.count ?? 0}</td>
          <td data-testid="summary-grade-{g}-due-total">{formatCents(byGrade.get(g)?.due ?? 0)}</td>
          <td data-testid="summary-grade-{g}-active">{byGrade.get(g)?.active ?? 0}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <table>
    <thead><tr><th>Period</th><th>Due</th></tr></thead>
    <tbody>
      {#each periods as p (p.id)}
        <tr>
          <td>{p.name}</td>
          <td data-testid="summary-period-{p.name}-due-total">{formatCents(dueByPeriod.get(p.id) ?? 0)}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <table>
    <thead><tr><th>Status</th><th>Claims</th></tr></thead>
    <tbody>
      {#each statuses as s (s)}
        <tr>
          <td>{s}</td>
          <td data-testid="summary-status-{s}-count">{statusCounts.get(s) ?? 0}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <table>
    <thead><tr><th>Void reason</th><th>Voided</th></tr></thead>
    <tbody>
      {#each [...voidCounts] as [reason, count] (reason)}
        <tr>
          <td>{reason}</td>
          <td data-testid="summary-void-{reason}-count">{count}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <table>
    <thead><tr><th>Tag</th><th>Due</th></tr></thead>
    <tbody>
      {#each tagDues as [tag, due] (tag)}
        <tr>
          <td>{tag}</td>
          <td data-testid="tag-{tag}-due-total">{formatCents(due)}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <table>
    <thead><tr><th>Month</th><th>Due</th></tr></thead>
    <tbody>
      {#each monthDues as [month, due] (month)}
        <tr>
          <td>{month}</td>
          <td data-testid="month-{month}-due-total">{formatCents(due)}</td>
        </tr>
      {/each}
    </tbody>
  </table>
</section>
