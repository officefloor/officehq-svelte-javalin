<script lang="ts">
  import { people, GRADES, gradeOn, retired, active, money } from '../people.svelte';
  import { periods, periodDue } from '../periods.svelte';
  import { personDue } from '../rates.svelte';
  import { session } from '../session.svelte';
  import { STATUSES, statusCount } from '../totals';
  import { tags, tagDueCents } from '../tags.svelte';

  // Per grade: the people on it today (retired people excluded) and their due-totals added up,
  // skipping those with no rate — as the list and the sheet's due-total do.
  let byGrade = $derived(
    GRADES.map((g) => {
      const on = people.list.filter((p) => !retired(p) && gradeOn(p, session.today) === g);
      return { grade: g, count: on.length, active: on.filter((p) => active(p, session.today)).length, due: on.reduce((sum, p) => sum + (personDue(p, session.today) ?? 0), 0) };
    }),
  );

  // Per period: its due-total, as the period list shows it.
  let byPeriod = $derived(periods.list.map((p) => ({ name: p.name, due: periodDue(p, people.list) })));

  // Per tag ever used on the sheet: the dues of the counted claims carrying it.
  let byTag = $derived(tags.list.map((t) => ({ tag: t, due: tagDueCents(t, people.list) })));

  // Per status: the count of the sheet's claims with that status.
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
          <td data-testid="summary-grade-{g.grade}-due-total">{money(g.due)}</td>
          <td data-testid="summary-grade-{g.grade}-active">{g.active}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <table>
    <thead><tr><th>Period</th><th>Due</th></tr></thead>
    <tbody>
      {#each byPeriod as p (p.name)}
        <tr><td>{p.name}</td><td data-testid="summary-period-{p.name}-due-total">{money(p.due)}</td></tr>
      {/each}
    </tbody>
  </table>
  <table>
    <thead><tr><th>Status</th><th>Claims</th></tr></thead>
    <tbody>
      {#each byStatus as s (s.status)}
        <tr><td>{s.status}</td><td data-testid="summary-status-{s.status}-count">{s.count}</td></tr>
      {/each}
    </tbody>
  </table>
  <table>
    <thead><tr><th>Tag</th><th>Due</th></tr></thead>
    <tbody>
      {#each byTag as t (t.tag)}
        <tr><td>{t.tag}</td><td data-testid="tag-{t.tag}-due-total">{money(t.due)}</td></tr>
      {/each}
    </tbody>
  </table>
</section>
