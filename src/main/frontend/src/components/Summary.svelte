<script lang="ts">
  import { fig } from '../locale.svelte';
  import { session } from '../session.svelte';
  import { active, classicDueCents, classicPeriodDueCents, gradeDueCents, gradeOn, money, people, periodDueCents, retired, reviewLateCount, pendingLateCount, STATUSES, statusCount, type Grade } from '../people.svelte';

  const grades = $derived(people.grades);

  // Per grade: the people not retired whose grade on the sheet's today is that grade, and their
  // due-totals added up (n/a skipped), the same figures their rows show, and how many are active.
  const byGrade = $derived(
    grades.map((g) => {
      const members = people.list.filter((p) => !retired(p) && gradeOn(p, session.today) === g);
      return {
        grade: g,
        count: members.length,
        active: members.filter(active).length,
        due: money(gradeDueCents(g, session.today)),
      };
    }),
  );

  // Per period (by from-date): its due-total and its change from the period before it; the
  // earliest has no change.
  const byPeriod = $derived(
    [...people.periods]
      .sort((a, b) => (a.from < b.from ? -1 : a.from > b.from ? 1 : 0))
      .map((p) => ({ period: p, due: periodDueCents(p) }))
      .map((row, i, rows) => ({ ...row, change: i === 0 ? null : row.due - rows[i - 1].due })),
  );
  const changeOf = $derived(new Map(byPeriod.map((r) => [r.period.name, r.change])));

  // Per status: every claim on the sheet, retired people's included.
  const byStatus = $derived(
    STATUSES.map((s) => ({ status: s, count: statusCount(s) })),
  );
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
          <td data-testid="summary-grade-{g.grade}-due-total">{fig(g.due)}</td>
          <td data-testid="summary-grade-{g.grade}-active">{g.active}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <table>
    <thead><tr><th>Period</th><th>Due total</th><th>Change</th></tr></thead>
    <tbody>
      {#each people.periods as p (p.name)}
        <tr>
          <td>{p.name}</td>
          <td data-testid="summary-period-{p.name}-due-total">{fig(money(periodDueCents(p)))}</td>
          <td data-testid="summary-period-{p.name}-change">{fig(changeOf.get(p.name) == null ? '' : money(changeOf.get(p.name)!))}</td>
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
        <td>REVIEW, late</td>
        <td data-testid="summary-review-late-count">{reviewLateCount()}</td>
      </tr>
      <tr>
        <td>PENDING, late</td>
        <td data-testid="summary-pending-late-count">{pendingLateCount()}</td>
      </tr>
    </tbody>
  </table>
  <table>
    <thead><tr><th>Void reason</th><th>Claims</th></tr></thead>
    <tbody>
      {#each people.voidReasons as r (r.reason)}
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
  <table>
    <thead><tr><th>Period</th><th>Due total</th></tr></thead>
    <tbody>
      {#each people.periods as p (p.name)}
        <tr>
          <td>{p.name}</td>
          <td data-testid="classic-period-{p.name}-due-total">{fig(money(classicPeriodDueCents(p)))}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <p>Due total: <span data-testid="classic-due-total">{fig(money(classicDueCents()))}</span></p>
</section>
