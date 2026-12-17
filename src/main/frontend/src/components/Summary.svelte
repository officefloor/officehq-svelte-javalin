<script lang="ts">
  import { fig } from '../locale.svelte';
  import { people, GRADES, gradeOn, retired, active, money } from '../people.svelte';
  import { periods, periodDue, periodClassicDue } from '../periods.svelte';
  import { personDue } from '../rates.svelte';
  import { session } from '../session.svelte';
  import { STATUSES, statusCount, reviewLateCount, sheetClassicDueCents } from '../totals';
  import { tags, tagDueCents, claimMonths, monthDueCents } from '../tags.svelte';
  import { voidReasons } from '../voidReasons.svelte';

  // Per grade: the people on it today (retired people excluded) and their due-totals added up,
  // skipping those with no rate — as the list and the sheet's due-total do.
  let byGrade = $derived(
    GRADES.map((g) => {
      const on = people.list.filter((p) => !retired(p) && gradeOn(p, session.today) === g);
      return { grade: g, count: on.length, active: on.filter((p) => active(p, session.today)).length, due: on.reduce((sum, p) => sum + (personDue(p, session.today) ?? 0), 0) };
    }),
  );

  // Per period (by from-date): its due-total, as the period list shows it, and its change from the
  // period before it — none for the earliest.
  let byPeriod = $derived.by(() => {
    const dues = periods.list.map((p) => ({ name: p.name, due: periodDue(p, people.list) }));
    return dues.map((p, i) => ({ ...p, change: i === 0 ? null : p.due - dues[i - 1].due }));
  });

  // The classic summary: per period its due-total counting each claim by its status now, and the
  // sheet's due-total with no trimming.
  let classicByPeriod = $derived(periods.list.map((p) => ({ name: p.name, due: periodClassicDue(p, people.list) })));
  let classicDue = $derived(sheetClassicDueCents(people.list, session.today));

  // Per tag ever used on the sheet: the dues of the counted claims carrying it.
  let byTag = $derived(tags.list.map((t) => ({ tag: t, due: tagDueCents(t, people.list) })));

  // Per calendar month any claim is dated in: the dues of the counted claims dated in it.
  let byMonth = $derived(claimMonths(people.list).map((m) => ({ month: m, due: monthDueCents(m, people.list) })));

  // Per void reason on the list: the count of VOID claims voided with it.
  let byVoidReason = $derived(
    voidReasons.list.map((r) => ({
      reason: r,
      count: people.list.reduce((n, p) => n + p.claims.filter((c) => c.status === 'VOID' && c.voidReason === r).length, 0),
    })),
  );

  // Per status: the count of the sheet's claims with that status.
  let reviewLateClaims = $derived(reviewLateCount(people.list, session.today));

  let byStatus = $derived(
    STATUSES.map((s) => ({ status: s, count: statusCount(people.list, s) })),
  );
</script>

<section data-testid="summary">
  <h2>Summary</h2>
  <table>
    <thead><tr><th>Grade</th><th>People</th><th>Due</th><th>Active</th></tr></thead>
    <tbody>
      {#each byGrade as g (g.grade)}
        <tr>
          <td>{g.grade}</td>
          <td data-testid="summary-grade-{g.grade}-count">{g.count}</td>
          <td data-testid="summary-grade-{g.grade}-due-total">{fig(money(g.due))}</td>
          <td data-testid="summary-grade-{g.grade}-active">{g.active}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <table>
    <thead><tr><th>Period</th><th>Due</th><th>Change</th></tr></thead>
    <tbody>
      {#each byPeriod as p (p.name)}
        <tr><td>{p.name}</td><td data-testid="summary-period-{p.name}-due-total">{fig(money(p.due))}</td><td data-testid="summary-period-{p.name}-change">{fig(p.change === null ? '' : money(p.change))}</td></tr>
      {/each}
    </tbody>
  </table>
  <table data-testid="classic-summary">
    <thead><tr><th>Classic period</th><th>Due</th></tr></thead>
    <tbody>
      {#each classicByPeriod as p (p.name)}
        <tr><td>{p.name}</td><td data-testid="classic-period-{p.name}-due-total">{fig(money(p.due))}</td></tr>
      {/each}
    </tbody>
    <tfoot><tr><td>Sheet (untrimmed)</td><td data-testid="classic-due-total">{fig(money(classicDue))}</td></tr></tfoot>
  </table>
  <table>
    <thead><tr><th>Status</th><th>Claims</th></tr></thead>
    <tbody>
      {#each byStatus as s (s.status)}
        <tr><td>{s.status}</td><td data-testid="summary-status-{s.status}-count">{s.count}</td></tr>
      {/each}
    </tbody>
    <tfoot><tr><td>Review late</td><td data-testid="summary-review-late-count">{reviewLateClaims}</td></tr></tfoot>
  </table>
  <table>
    <thead><tr><th>Tag</th><th>Due</th></tr></thead>
    <tbody>
      {#each byTag as t (t.tag)}
        <tr><td>{t.tag}</td><td data-testid="tag-{t.tag}-due-total">{fig(money(t.due))}</td></tr>
      {/each}
    </tbody>
  </table>
  <table>
    <thead><tr><th>Month</th><th>Due</th></tr></thead>
    <tbody>
      {#each byMonth as m (m.month)}
        <tr><td>{m.month}</td><td data-testid="month-{m.month}-due-total">{fig(money(m.due))}</td></tr>
      {/each}
    </tbody>
  </table>
  <table>
    <thead><tr><th>Void reason</th><th>Voided</th></tr></thead>
    <tbody>
      {#each byVoidReason as v (v.reason)}
        <tr><td>{v.reason}</td><td data-testid="summary-void-{v.reason}-count">{v.count}</td></tr>
      {/each}
    </tbody>
  </table>
</section>
