<script lang="ts">
  import { formatCents, figure } from '../money';

  let {
    grades,
    periods,
    statuses,
    voids,
    reviewLate,
    pendingLate,
  }: {
    /** Per grade: the count of people on it today (retired left out), how many of them are active, and their due-totals in cents. */
    grades: { grade: string; count: number; active: number; dueTotal: number }[];
    /** Per period: its due-total in cents, and its change in cents from the period before it by start date (null for the earliest). */
    periods: { name: string; dueTotal: number; change: number | null }[];
    /** Per status: the count of claims with it. */
    statuses: { status: string; count: number }[];
    /** Per void reason on the sheet's list: the count of VOID claims voided with it. */
    voids: { reason: string; count: number }[];
    /** How many REVIEW claims are past the sheet's review SLA. */
    reviewLate: number;
    /** How many PENDING claims are past the sheet's pending SLA. */
    pendingLate: number;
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
          <td data-testid="summary-grade-{g.grade}-due-total">{figure(formatCents(g.dueTotal))}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <table>
    <thead><tr><th>Period</th><th>Due total</th><th>Change</th></tr></thead>
    <tbody>
      {#each periods as p (p.name)}
        <tr>
          <td>{p.name}</td>
          <td data-testid="summary-period-{p.name}-due-total">{figure(formatCents(p.dueTotal))}</td>
          <td data-testid="summary-period-{p.name}-change">{figure(p.change === null ? '' : formatCents(p.change))}</td>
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
  <p>Review late <span data-testid="summary-review-late-count">{reviewLate}</span></p>
  <p>Pending late <span data-testid="summary-pending-late-count">{pendingLate}</span></p>
  {#if voids.length > 0}
    <table>
      <thead><tr><th>Void reason</th><th>Claims</th></tr></thead>
      <tbody>
        {#each voids as v (v.reason)}
          <tr>
            <td>{v.reason}</td>
            <td data-testid="summary-void-{v.reason}-count">{v.count}</td>
          </tr>
        {/each}
      </tbody>
    </table>
  {/if}
</section>
