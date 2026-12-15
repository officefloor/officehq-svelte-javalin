<script lang="ts">
  import { fig } from '../locale.svelte';
  import { claims, money, pendingLateCount, reviewLateCount } from '../claims.svelte';
  import { gradeFigures, isActive, periodDueCents, monthDueTotals, statusCounts, tagDueTotals, voidReasonCounts } from '../figures.svelte';
  import { people } from '../people.svelte';
  import { periods } from '../periods.svelte';
  import { voidReasons } from '../voidReasons.svelte';

  /** Per grade: the people not retired on it today, their due-totals added up (n/a skipped), and how many are active. */
  const grades = $derived(
    gradeFigures().map(({ grade, people: on, due }) => ({ grade, count: on.length, due, active: on.filter(isActive).length })),
  );

  /** Per period: its due-total, and the change from the period before it by start date (null for the earliest). */
  const periodRows = $derived.by(() => {
    const rows = periods.list.map((p) => ({ p, due: periodDueCents(p, people.list) }));
    const byStart = [...rows].sort((a, b) => a.p.from.localeCompare(b.p.from) || a.p.id - b.p.id);
    const change = new Map<number, number | null>();
    byStart.forEach((r, i) => change.set(r.p.id, i === 0 ? null : r.due - byStart[i - 1].due));
    return rows.map((r) => ({ ...r, change: change.get(r.p.id) ?? null }));
  });

  /** Per status: how many of the sheet's claims have it. */
  const statuses = $derived(statusCounts());

  /** How many REVIEW claims are past the sheet's review SLA. */
  const reviewLate = $derived(reviewLateCount());
  /** How many PENDING claims are past the sheet's pending SLA. */
  const pendingLate = $derived(pendingLateCount());

  /** Per tag ever used on the sheet: the due-total of the claims that count which carry it. */
  const tags = $derived(tagDueTotals());

  /** Per calendar month any claim is dated in: the due-total of the claims that count dated in it. */
  const months = $derived(monthDueTotals());

  /** Per reason on the sheet's void reasons: how many VOID claims were voided with it. */
  const voids = $derived(voidReasonCounts(voidReasons.list.map((r) => r.reason)));
</script>

<section data-testid="summary">
  <h3>Summary</h3>
  <table data-testid="summary-grades">
    <thead><tr><th>Grade</th><th>People</th><th>Due total</th><th>Active</th></tr></thead>
    <tbody>
      {#each grades as g (g.grade)}
        <tr>
          <td>{g.grade}</td>
          <td data-testid="summary-grade-{g.grade}-count">{g.count}</td>
          <td data-testid="summary-grade-{g.grade}-due-total">{fig(money(g.due))}</td>
          <td data-testid="summary-grade-{g.grade}-active">{g.active}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <table data-testid="summary-periods">
    <thead><tr><th>Period</th><th>Due total</th><th>Change</th></tr></thead>
    <tbody>
      {#each periodRows as { p, due, change } (p.id)}
        <tr>
          <td>{p.name}</td>
          <td data-testid="summary-period-{p.name}-due-total">{fig(money(due))}</td>
          <td data-testid="summary-period-{p.name}-change">{fig(change === null ? '' : money(change))}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <table data-testid="summary-statuses">
    <thead><tr><th>Status</th><th>Claims</th></tr></thead>
    <tbody>
      {#each statuses as s (s.status)}
        <tr>
          <td>{s.status}</td>
          <td data-testid="summary-status-{s.status}-count">{s.count}</td>
        </tr>
      {/each}
      <tr>
        <td>Review late</td>
        <td data-testid="summary-review-late-count">{reviewLate}</td>
      </tr>
      <tr>
        <td>Pending late</td>
        <td data-testid="summary-pending-late-count">{pendingLate}</td>
      </tr>
    </tbody>
  </table>
  <table data-testid="summary-tags">
    <thead><tr><th>Tag</th><th>Due total</th></tr></thead>
    <tbody>
      {#each tags as t (t.tag)}
        <tr>
          <td>{t.tag}</td>
          <td data-testid="tag-{t.tag}-due-total">{fig(money(t.due))}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <table data-testid="summary-months">
    <thead><tr><th>Month</th><th>Due total</th></tr></thead>
    <tbody>
      {#each months as m (m.month)}
        <tr>
          <td>{m.month}</td>
          <td data-testid="month-{m.month}-due-total">{fig(money(m.due))}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <table data-testid="summary-void-reasons">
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
</section>
