<script lang="ts">
  import { fig } from '../locale.svelte';
  import { people, money, cents, GRADES, gradeOn, retired } from '../people.svelte';
  import { personDue } from '../rates.svelte';
  import { session } from '../session.svelte';
  import { STATUSES, sheetDueCents, sheetOverdueCents, statusCount } from '../totals';

  // The sheet and all its descendants: this sheet's own figures as the header shows them, plus
  // its descendants' (each as that sheet shows it), added up. With no children, its own figures.
  // As of a date, every sheet of the tree is taken as it stood then: the server's figures then include this sheet's own.
  let own = $derived(session.asOf === null ? people.list : []);
  let peopleCount = $derived(own.length + session.descendants.people);
  let dueTotal = $derived(money(sheetDueCents(own, session.today) + cents(session.descendants.dueTotal)));
  let overdueTotal = $derived(money(sheetOverdueCents(own, session.today) + cents(session.descendants.overdueTotal)));

  // Per grade: the due-totals of the people on it on each sheet's today (retired people left out),
  // added up over the tree — as the summary shows them per sheet.
  let byGrade = $derived(
    GRADES.map((g) => {
      const on = own.filter((p) => !retired(p) && gradeOn(p, session.today) === g);
      const mine = on.reduce((sum, p) => sum + (personDue(p, session.today) ?? 0), 0);
      return { grade: g, due: money(mine + cents(session.descendants.gradeDue[g] ?? '0.00')) };
    }),
  );

  // Per status: the count of claims in it over the tree.
  let byStatus = $derived(
    STATUSES.map((s) => ({ status: s, count: statusCount(own, s) + (session.descendants.statuses[s] ?? 0) })),
  );
</script>

<section data-testid="consolidated">
  <h2>Consolidated (this sheet and its descendants)</h2>
  <span>People <strong data-testid="consolidated-people-count">{peopleCount}</strong></span>
  <span>Due <strong data-testid="consolidated-due-total">{fig(dueTotal)}</strong></span>
  <span>Overdue <strong data-testid="consolidated-overdue-total">{fig(overdueTotal)}</strong></span>
  <table>
    <thead><tr><th>Grade</th><th>Due</th></tr></thead>
    <tbody>
      {#each byGrade as g (g.grade)}
        <tr><td>{g.grade}</td><td data-testid="consolidated-grade-{g.grade}-due-total">{fig(g.due)}</td></tr>
      {/each}
    </tbody>
  </table>
  <table>
    <thead><tr><th>Status</th><th>Claims</th></tr></thead>
    <tbody>
      {#each byStatus as s (s.status)}
        <tr><td>{s.status}</td><td data-testid="consolidated-status-{s.status}-count">{s.count}</td></tr>
      {/each}
    </tbody>
  </table>
</section>
