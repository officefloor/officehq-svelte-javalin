<script lang="ts">
  import { grades } from '../grades.svelte';
  import { fig } from '../locale.svelte';
  import { people, isActive, gradeOf } from '../people.svelte';
  import { claimsOf } from '../claims.svelte';
  import { statusCounts, reviewLateCount, pendingLateCount, classicSheetDueCents, gradeDueCents } from '../totals.svelte';
  import { periods, periodDueCents, classicPeriodDueCents } from '../periods.svelte';
  import { showDue, showHundredths } from '../rates.svelte';
  import { voidReasons } from '../voidReasons.svelte';


  // Per grade: the people on it today (retired people left out), their due-totals added up,
  // the same figures as their rows (a due-total that is n/a adds nothing), and how many are active.
  const byGrade = $derived(
    grades.list.map((grade) => {
      let count = 0;
      let active = 0;
      for (const p of people.list) {
        if (p.retiredFrom !== null || gradeOf(p) !== grade) continue;
        count += 1;
        if (isActive(p, claimsOf(p.id))) active += 1;
      }
      return { grade, count, total: showDue(gradeDueCents(grade)), active };
    }),
  );

  // Per period: its due-total, and the change from the period before it by start date
  // (null for the earliest).
  const byPeriod = $derived.by(() => {
    const due = new Map(periods.list.map((p) => [p.id, periodDueCents(p)]));
    const prev = new Map<number, bigint | null>();
    const sorted = [...periods.list].sort((a, b) => (a.from < b.from ? -1 : a.from > b.from ? 1 : 0));
    sorted.forEach((p, i) => prev.set(p.id, i === 0 ? null : due.get(sorted[i - 1].id)!));
    return periods.list.map((p) => {
      const cents = due.get(p.id)!;
      const before = prev.get(p.id) ?? null;
      return { p, total: showDue(cents), change: before === null ? '' : showHundredths(cents - before) };
    });
  });

  // The classic summary: per period, its due-total counting each claim by its status now (a closed
  // period keeps its fixed figure), and the sheet's due-total with no trimming.
  const classicPeriods = $derived(periods.list.map((p) => ({ p, total: showDue(classicPeriodDueCents(p)) })));
  const classicTotal = $derived(showDue(classicSheetDueCents()));

  // Per status: how many claims on the sheet have it.
  const byStatus = $derived(statusCounts());

  // How many REVIEW claims are past the review SLA.
  const reviewLate = $derived(reviewLateCount());

  // How many PENDING claims are past the pending SLA.
  const pendingLate = $derived(pendingLateCount());
</script>

<section data-testid="summary">
  <h2>Summary</h2>
  <table data-testid="summary-grades">
    <thead><tr><th>Grade</th><th>People</th><th>Due total</th><th>Active</th></tr></thead>
    <tbody>
      {#each byGrade as g (g.grade)}
        <tr>
          <td>{g.grade}</td>
          <td data-testid="summary-grade-{g.grade}-count">{g.count}</td>
          <td data-testid="summary-grade-{g.grade}-due-total">{fig(g.total)}</td>
          <td data-testid="summary-grade-{g.grade}-active">{g.active}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <table data-testid="summary-periods">
    <thead><tr><th>Period</th><th>Due total</th><th>Change</th></tr></thead>
    <tbody>
      {#each byPeriod as { p, total, change } (p.id)}
        <tr>
          <td>{p.name}</td>
          <td data-testid="summary-period-{p.name}-due-total">{fig(total)}</td>
          <td data-testid="summary-period-{p.name}-change">{fig(change)}</td>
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
  <p>Late for review: <span data-testid="summary-review-late-count">{reviewLate}</span></p>
  <p>Late while pending: <span data-testid="summary-pending-late-count">{pendingLate}</span></p>
  <table data-testid="summary-void-reasons">
    <thead><tr><th>Void reason</th><th>Claims voided with it</th></tr></thead>
    <tbody>
      {#each voidReasons.list as r (r.reason)}
        <tr>
          <td>{r.reason}</td>
          <td data-testid="summary-void-{r.reason}-count">{r.count}</td>
        </tr>
      {/each}
    </tbody>
  </table>
</section>

<section data-testid="classic-summary">
  <h2>Classic summary</h2>
  <table data-testid="classic-periods">
    <thead><tr><th>Period</th><th>Due total</th></tr></thead>
    <tbody>
      {#each classicPeriods as { p, total } (p.id)}
        <tr>
          <td>{p.name}</td>
          <td data-testid="classic-period-{p.name}-due-total">{fig(total)}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <p>Sheet due total: <span data-testid="classic-due-total">{fig(classicTotal)}</span></p>
</section>
