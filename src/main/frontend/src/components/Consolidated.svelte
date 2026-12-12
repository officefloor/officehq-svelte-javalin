<script lang="ts">
  import { figure } from '../state/locale.svelte';
  // The consolidated figures over the loaded sheet and all its descendants: its own figures as the
  // screen shows them, plus its descendants' as each of those sheets shows them (while shown as of a
  // date, every sheet of the tree as it stood at the end of that day).
  import { people, isRetired, GRADES } from '../state/people.svelte';
  import { cents, money, statusCounts } from '../state/claims.svelte';
  import { sheetDueTotal, sheetOverdueTotal, dueTotal } from '../state/rates.svelte';
  import { gradeNow } from '../state/grades';
  import { descendants } from '../state/descendants.svelte';

  const below = $derived(descendants.sheet === people.sheet ? descendants.totals : null);
  const count = $derived(people.list.length + (below?.people ?? 0));
  const due = $derived(money(cents(sheetDueTotal(people.list)) + cents(below?.dueTotal ?? '0.00')));
  const overdue = $derived(money(cents(sheetOverdueTotal(people.list)) + cents(below?.overdueTotal ?? '0.00')));
  // Per grade: the due-totals of the people on it today (retired people left out), over the tree.
  const byGrade = $derived(
    GRADES.map((grade) => {
      const own = dueTotal(people.list.filter((p) => !isRetired(p) && gradeNow(p) === grade));
      return { grade, due: money(cents(own) + cents(below?.gradeDueTotals[grade] ?? '0.00')) };
    }),
  );
  // Per status: how many claims are in it, over the tree.
  const byStatus = $derived(
    statusCounts().map((s) => ({ status: s.status, count: s.count + (below?.statusCounts[s.status] ?? 0) })),
  );
</script>

<section data-testid="consolidated">
  <span>Consolidated people <strong data-testid="consolidated-people-count">{count}</strong></span>
  <span>Consolidated due-total <strong data-testid="consolidated-due-total">{figure(due)}</strong></span>
  <span>Consolidated overdue-total <strong data-testid="consolidated-overdue-total">{figure(overdue)}</strong></span>
  {#each byGrade as g (g.grade)}
    <span>Grade {g.grade} due-total <strong data-testid="consolidated-grade-{g.grade}-due-total">{figure(g.due)}</strong></span>
  {/each}
  {#each byStatus as s (s.status)}
    <span>{s.status} claims <strong data-testid="consolidated-status-{s.status}-count">{s.count}</strong></span>
  {/each}
</section>

<style>
  section {
    display: flex;
    flex-wrap: wrap;
    gap: 1rem;
  }
</style>
