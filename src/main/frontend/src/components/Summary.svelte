<script lang="ts">
  import { figure } from '../locale.svelte';
  // The summary panel: figures drawn from the same lists and helpers the screen shows, so they agree.
  import { people, GRADES } from '../people.svelte';
  import { money } from '../claims.svelte';
  import { periods, periodDueCents, classicPeriodDueCents } from '../periods.svelte';
  import { gradeOn } from '../rates.svelte';
  import { session, shownToday } from '../session.svelte';
  import { voidReasons } from '../voidReasons.svelte';
  import { classicSheetDueCents, dueTotalOf, isActive, pendingLateCount, reviewLateCount, statusCounts } from '../totals.svelte';

  // Per grade: the people (retired excluded) on it on the sheet's today, their due-totals added
  // up, skipping those that are n/a, and how many of them are active.
  const byGrade = $derived(GRADES.map((g) => {
    const on = people.list.filter((p) => p.retiredFrom === null && gradeOn(p.grades, shownToday()) === g);
    const due = on.reduce((sum, p) => sum + (dueTotalOf(p) ?? 0), 0);
    return { grade: g, count: on.length, due, active: on.filter(isActive).length };
  }));

  // Per period (ordered by from-date): its due-total and the change from the period before it;
  // the earliest has no change (null).
  const byPeriod = $derived.by(() => {
    const sorted = [...periods.list].sort((a, b) => a.from.localeCompare(b.from));
    return sorted.map((p, i) => {
      const due = periodDueCents(p);
      const change = i === 0 ? null : due - periodDueCents(sorted[i - 1]);
      return { period: p, due, change };
    });
  });

  // The classic summary: per period, its due-total counting each claim by its status now (a closed
  // period keeps its fixed figure), and the sheet's due-total with no trimming.
  const classicByPeriod = $derived(byPeriod.map(({ period }) => ({ period, due: classicPeriodDueCents(period) })));
  const classicDue = $derived(classicSheetDueCents());

  const byStatus = $derived(statusCounts());
  const reviewLate = $derived(reviewLateCount());
  const pendingLate = $derived(pendingLateCount());
</script>

<section data-testid="summary">
  <h2>Summary</h2>
  <table>
    <thead><tr><th>Grade</th><th>People</th><th>Due total</th><th>Active</th></tr></thead>
    <tbody>
      {#each byGrade as g (g.grade)}
        <tr>
          <td>{g.grade}</td>
          <td data-testid="summary-grade-{g.grade}-count">{g.count}</td>
          <td data-testid="summary-grade-{g.grade}-due-total">{figure(money(g.due))}</td>
          <td data-testid="summary-grade-{g.grade}-active">{g.active}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <table>
    <thead><tr><th>Period</th><th>Due total</th><th>Change</th></tr></thead>
    <tbody>
      {#each byPeriod as { period: p, due, change } (p.id)}
        <tr>
          <td>{p.name}</td>
          <td data-testid="summary-period-{p.name}-due-total">{figure(money(due))}</td>
          <td data-testid="summary-period-{p.name}-change">{figure(change === null ? '' : money(change))}</td>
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
      <tr>
        <td>Late for review</td>
        <td data-testid="summary-review-late-count">{reviewLate}</td>
      </tr>
      <tr>
        <td>Late pending</td>
        <td data-testid="summary-pending-late-count">{pendingLate}</td>
      </tr>
    </tbody>
  </table>
  <table>
    <thead><tr><th>Void reason</th><th>Claims</th></tr></thead>
    <tbody>
      {#each voidReasons.list as v (v.reason)}
        <tr>
          <td>{v.reason}</td>
          <td data-testid="summary-void-{v.reason}-count">{v.count}</td>
        </tr>
      {/each}
    </tbody>
  </table>
</section>

<section data-testid="classic-summary">
  <h2>Classic summary</h2>
  <table>
    <thead><tr><th>Period</th><th>Due total</th></tr></thead>
    <tbody>
      {#each classicByPeriod as { period: p, due } (p.id)}
        <tr>
          <td>{p.name}</td>
          <td data-testid="classic-period-{p.name}-due-total">{figure(money(due))}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <p>Sheet due total: <span data-testid="classic-due-total">{figure(money(classicDue))}</span></p>
</section>
