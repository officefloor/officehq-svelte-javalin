<script lang="ts">
  import { figure } from '../state/locale.svelte';
  // The sheet's figures gathered by grade, period and status, worked out from the same state and
  // functions the lists use, so every figure agrees with them.
  import { people, isRetired, GRADES } from '../state/people.svelte';
  import { statusCounts, reviewLateCount, isActive, sheetTags, sheetMonths } from '../state/claims.svelte';
  import { periods, periodDue, periodChange, classicPeriodDue } from '../state/periods.svelte';
  import { dueTotal, tagDueTotal, monthDueTotal } from '../state/rates.svelte';
  import { gradeNow } from '../state/grades';
  import { voidReasons } from '../state/voidReasons.svelte';

  // Per grade: the people on it today, retired people left out, and how many of them are active.
  const byGrade = $derived(
    GRADES.map((grade) => {
      const onGrade = people.list.filter((p) => !isRetired(p) && gradeNow(p) === grade);
      return { grade, count: onGrade.length, due: dueTotal(onGrade), active: onGrade.filter((p) => isActive(p.id)).length };
    }),
  );

  const byStatus = $derived(statusCounts());
</script>

<section data-testid="summary">
  <h2>Summary</h2>
  <table>
    <thead><tr><th>Grade</th><th>People</th><th>Due-total</th><th>Active</th></tr></thead>
    <tbody>
      {#each byGrade as g (g.grade)}
        <tr>
          <td>{g.grade}</td>
          <td data-testid="summary-grade-{g.grade}-count">{g.count}</td>
          <td data-testid="summary-grade-{g.grade}-due-total">{figure(g.due)}</td>
          <td data-testid="summary-grade-{g.grade}-active">{g.active}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <table>
    <thead><tr><th>Period</th><th>Due-total</th><th>Change</th></tr></thead>
    <tbody>
      {#each periods.list as p (p.name)}
        <tr>
          <td>{p.name}</td>
          <td data-testid="summary-period-{p.name}-due-total">{figure(periodDue(p, people.list))}</td>
          <td data-testid="summary-period-{p.name}-change">{figure(periodChange(p, people.list))}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <table>
    <thead><tr><th>Tag</th><th>Due-total</th></tr></thead>
    <tbody>
      {#each sheetTags() as tag (tag)}
        <tr>
          <td>{tag}</td>
          <td data-testid="tag-{tag}-due-total">{figure(tagDueTotal(tag, people.list))}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <table>
    <thead><tr><th>Month</th><th>Due-total</th></tr></thead>
    <tbody>
      {#each sheetMonths() as month (month)}
        <tr>
          <td>{month}</td>
          <td data-testid="month-{month}-due-total">{figure(monthDueTotal(month, people.list))}</td>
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
        <td>REVIEW late</td>
        <td data-testid="summary-review-late-count">{reviewLateCount()}</td>
      </tr>
    </tbody>
  </table>
  <section data-testid="classic-summary">
    <h3>Classic summary</h3>
    <table>
      <thead><tr><th>Period</th><th>Due-total</th></tr></thead>
      <tbody>
        {#each periods.list as p (p.name)}
          <tr>
            <td>{p.name}</td>
            <td data-testid="classic-period-{p.name}-due-total">{figure(classicPeriodDue(p, people.list))}</td>
          </tr>
        {/each}
      </tbody>
    </table>
    <p>Sheet due-total <strong data-testid="classic-due-total">{figure(dueTotal(people.list))}</strong></p>
  </section>
  {#if voidReasons.list.length > 0}
    <table>
      <thead><tr><th>Void reason</th><th>Claims</th></tr></thead>
      <tbody>
        {#each voidReasons.list as r (r.reason)}
          <tr>
            <td>{r.reason}</td>
            <td data-testid="summary-void-{r.reason}-count">{r.count}</td>
          </tr>
        {/each}
      </tbody>
    </table>
  {/if}
</section>
