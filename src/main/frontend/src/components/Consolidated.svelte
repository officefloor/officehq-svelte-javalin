<script lang="ts">
  import { grades } from '../grades.svelte';
  import { fig } from '../locale.svelte';
  import { session } from '../session.svelte';
  import { people } from '../people.svelte';
  import { gradeDueCents, statusCounts, trimmedSum } from '../totals.svelte';
  import { liveClaims } from '../people.svelte';
  import { claimsOf } from '../claims.svelte';
  import { showHundredths, personDueCents, overdueOf, settledOpenOf } from '../rates.svelte';
  import { personCutCents } from '../pools.svelte';
  import { descendants, loadDescendants, distinctPeople, type PersonFigures } from '../consolidated.svelte';

  // Every load of a sheet (including re-loading the same one) re-reads its descendants' figures.
  $effect(() => {
    void session.loadCount;
    loadDescendants(session.sheet).catch(() => {});
  });

  // The sheet's own people's figures, as their rows show them, plus its descendants'. Shown as of a
  // date, both are as of that date: the rows' figures are, and the descendants' are read with it.
  const below = $derived(descendants.sheet === session.sheet ? descendants
    : { persons: [] as PersonFigures[], gradeDueCents: {} as Record<string, bigint>, statusCounts: {} as Record<string, number> });
  const own = $derived(people.list.map((p): PersonFigures => {
    const list = liveClaims(p, claimsOf(p.id));
    const so = settledOpenOf(list, p);
    return {
      settledCents: so.settled,
      openCents: so.open,
      cutCents: personCutCents(p.id),
      keys: [p.name, ...(p.aliases ?? [])].map((n) => n.trim().toLowerCase()),
      dueCents: personDueCents(list, p),
      overdueCents: overdueOf(list, p).cents,
    };
  }));
  const tree = $derived([...own, ...below.persons]);
  // Each person counts once over the tree; the totals are trimmed once over all its people.
  const peopleCount = $derived(distinctPeople(tree));
  const dueTotal = $derived(showHundredths(trimmedSum(tree.flatMap((p) => (p.dueCents === null ? [] : [p.dueCents])))));
  const overdueTotal = $derived(showHundredths(trimmedSum(tree.map((p) => p.overdueCents))));
  const settledTotal = $derived(showHundredths(trimmedSum(tree.map((p) => p.settledCents))));
  const openTotal = $derived(showHundredths(trimmedSum(tree.map((p) => p.openCents))));
  const cutTotal = $derived(showHundredths(trimmedSum(tree.map((p) => p.cutCents))));
  // Per grade: the people on it today (retired left out), their due-totals added up over the tree.
  const byGrade = $derived(grades.list.map((grade) => ({
    grade, total: showHundredths(gradeDueCents(grade) + (below.gradeDueCents[grade] ?? 0n)),
  })));
  // Per status: how many claims over the tree have it.
  const byStatus = $derived(statusCounts().map(({ status, count }) => ({
    status, count: count + (below.statusCounts[status] ?? 0),
  })));
</script>

<section data-testid="consolidated">
  <p>
    Consolidated (this sheet and its descendants):
    people <strong data-testid="consolidated-people-count">{peopleCount}</strong>,
    due total <strong data-testid="consolidated-due-total">{fig(dueTotal)}</strong>,
    overdue total <strong data-testid="consolidated-overdue-total">{fig(overdueTotal)}</strong>,
    settled total <strong data-testid="consolidated-settled-total">{fig(settledTotal)}</strong>,
    open total <strong data-testid="consolidated-open-total">{fig(openTotal)}</strong>,
    cut total <strong data-testid="consolidated-cut-total">{fig(cutTotal)}</strong>
  </p>
  <table data-testid="consolidated-grades">
    <thead><tr><th>Grade</th><th>Due total</th></tr></thead>
    <tbody>
      {#each byGrade as g (g.grade)}
        <tr>
          <td>{g.grade}</td>
          <td data-testid="consolidated-grade-{g.grade}-due-total">{fig(g.total)}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <table data-testid="consolidated-statuses">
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
