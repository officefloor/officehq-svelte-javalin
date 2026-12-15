<script lang="ts">
  import { figure } from '../locale.svelte';
  // The consolidated figures: the sheet's own (as its header shows them) plus those of all its descendants.
  import { people, GRADES } from '../people.svelte';
  import { gradeOn } from '../rates.svelte';
  import { session, shownToday } from '../session.svelte';
  import { cents, money } from '../claims.svelte';
  import { dueTotalOf, nameKey, overdueFor, splitTotalsOf, statusCounts, trimmedSum } from '../totals.svelte';
  import { personCutCents } from '../cuts.svelte';
  import { descendants } from '../consolidated.svelte';

  // Viewed as of a date, the sheet's own figures (as its header shows them) and its descendants' are all as of that date.
  const below = $derived(descendants.figures);
  // Every person of the tree, the sheet's own and its descendants': their name/alias keys and figures in cents.
  const tree = $derived([
    ...people.list.map((p) => ({
      keys: [p.name, ...p.aliases].map(nameKey),
      due: dueTotalOf(p),
      overdue: overdueFor(p).cents,
      ...splitTotalsOf(p),
      cut: Number(personCutCents(p.id))
    })),
    ...(below.persons ?? []).map((p) => ({
      keys: p.keys,
      due: p.dueTotal === null ? null : cents(p.dueTotal),
      overdue: cents(p.overdueTotal),
      settled: cents(p.settledTotal ?? '0.00'),
      open: cents(p.openTotal ?? '0.00'),
      cut: cents(p.cutTotal ?? '0.00')
    }))
  ]);
  // Each person once across the tree: people whose names or aliases match, as names are compared, are one.
  const peopleCount = $derived.by(() => {
    const parent = tree.map((_, i) => i);
    const find = (i: number): number => (parent[i] === i ? i : (parent[i] = find(parent[i])));
    const byKey = new Map<string, number>();
    tree.forEach((p, i) => {
      for (const k of p.keys) {
        const j = byKey.get(k);
        if (j === undefined) byKey.set(k, i);
        else parent[find(i)] = find(j);
      }
    });
    return new Set(tree.map((_, i) => find(i))).size;
  });
  // The trim rule once over the whole tree: every person's figure, leaving out the single highest and lowest.
  const dueTotal = $derived(trimmedSum(tree.map((p) => p.due).filter((d): d is number => d !== null)));
  const overdueTotal = $derived(trimmedSum(tree.map((p) => p.overdue)));
  const settledTotal = $derived(trimmedSum(tree.map((p) => p.settled)));
  const openTotal = $derived(trimmedSum(tree.map((p) => p.open)));
  const cutTotal = $derived(trimmedSum(tree.map((p) => p.cut)));

  // Per grade: the sheet's own due-totals of the people on it (retired left out, as its summary shows them)
  // plus the descendants'; per status: the sheet's own claims in it plus the descendants'.
  const byGrade = $derived(GRADES.map((g) => {
    const own = people.list
      .filter((p) => p.retiredFrom === null && gradeOn(p.grades, shownToday()) === g)
      .reduce((sum, p) => sum + (dueTotalOf(p) ?? 0), 0);
    return { grade: g, due: own + cents(below.gradeDueTotals[g] ?? '0.00') };
  }));
  const byStatus = $derived(statusCounts().map((s) => ({ status: s.status, count: s.count + (below.statusCounts[s.status] ?? 0) })));
</script>

<section data-testid="consolidated">
  <h2>Consolidated (this sheet and its descendants)</h2>
  <p>
    People <strong data-testid="consolidated-people-count">{peopleCount}</strong>
    Due total <strong data-testid="consolidated-due-total">{figure(money(dueTotal))}</strong>
    Overdue total <strong data-testid="consolidated-overdue-total">{figure(money(overdueTotal))}</strong>
    Settled total <strong data-testid="consolidated-settled-total">{figure(money(settledTotal))}</strong>
    Open total <strong data-testid="consolidated-open-total">{figure(money(openTotal))}</strong>
    Cut total <strong data-testid="consolidated-cut-total">{figure(money(cutTotal))}</strong>
  </p>
  <table>
    <thead><tr><th>Grade</th><th>Due total</th></tr></thead>
    <tbody>
      {#each byGrade as g (g.grade)}
        <tr>
          <td>{g.grade}</td>
          <td data-testid="consolidated-grade-{g.grade}-due-total">{figure(money(g.due))}</td>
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
          <td data-testid="consolidated-status-{s.status}-count">{s.count}</td>
        </tr>
      {/each}
    </tbody>
  </table>
</section>
