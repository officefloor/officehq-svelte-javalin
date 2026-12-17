<script lang="ts">
  import { fig } from '../locale.svelte';
  import { people, money, cents, GRADES, gradeOn, retired, nameKey } from '../people.svelte';
  import { personDue, overdueCents, settledCents, openCents } from '../rates.svelte';
  import { personCutCents, trimmedCutTotal } from '../pools.svelte';
  import { session } from '../session.svelte';
  import { STATUSES, statusCount, trimmedSum } from '../totals';

  // The sheet and all its descendants. As of a date, every sheet of the tree is taken as it stood
  // then: the server's figures then include this sheet's own.
  let own = $derived(session.asOf === null ? people.list : []);

  // Every person of the tree: their due-total in cents (null: n/a), overdue in cents, and keys.
  let members = $derived([
    ...own.map((p) => ({
      due: personDue(p, session.today),
      overdue: overdueCents(p, session.today),
      settled: settledCents(p),
      open: openCents(p),
      cut: personCutCents(p.id),
      keys: [nameKey(p.name), ...p.aliases.map(nameKey)],
    })),
    ...session.descendants.members.map((m) => ({
      due: m.due === 'n/a' ? null : cents(m.due),
      overdue: cents(m.overdue),
      settled: cents(m.settled ?? '0.00'),
      open: cents(m.open ?? '0.00'),
      cut: BigInt(cents(m.cut ?? '0.00')),
      keys: m.keys,
    })),
  ]);

  // Each person once across the tree: people whose names or aliases match are one person.
  let peopleCount = $derived.by(() => {
    const parent = members.map((_, i) => i);
    const find = (i: number): number => (parent[i] === i ? i : (parent[i] = find(parent[i])));
    const byKey = new Map<string, number>();
    members.forEach((m, i) => {
      for (const k of m.keys) {
        const j = byKey.get(k);
        if (j === undefined) byKey.set(k, i);
        else parent[find(i)] = find(j);
      }
    });
    return members.filter((_, i) => find(i) === i).length;
  });

  // Trimmed once over every person of the tree (n/a is no figure).
  let dueTotal = $derived(money(trimmedSum(members.map((m) => m.due).filter((d): d is number => d !== null))));
  let overdueTotal = $derived(money(trimmedSum(members.map((m) => m.overdue))));
  let settledTotal = $derived(money(trimmedSum(members.map((m) => m.settled))));
  let openTotal = $derived(money(trimmedSum(members.map((m) => m.open))));
  let cutTotal = $derived(trimmedCutTotal(members.map((m) => m.cut)));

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
  <span>Settled <strong data-testid="consolidated-settled-total">{fig(settledTotal)}</strong></span>
  <span>Open <strong data-testid="consolidated-open-total">{fig(openTotal)}</strong></span>
  <span>Cut <strong data-testid="consolidated-cut-total">{fig(cutTotal)}</strong></span>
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
