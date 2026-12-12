<script lang="ts">
  import { figure } from '../state/locale.svelte';
  // The consolidated figures over the loaded sheet and all its descendants (while shown as of a date,
  // every sheet of the tree as it stood at the end of that day). The due-, overdue-, settled-, open-
  // and cut totals trim the
  // highest and lowest person's figure once over all people of the tree; the people count counts
  // people whose names or aliases match as one.
  import { people, isRetired, GRADES, poolMemberRetired, poolMemberHeld } from '../state/people.svelte';
  import { cents, money, statusCounts } from '../state/claims.svelte';
  import { dueTotal, personDueCents, personOverdueCents, personSettledCents, personOpenCents, trimmedSum } from '../state/rates.svelte';
  import { pools, personCutCents } from '../state/pools.svelte';
  import { settings } from '../state/settings.svelte';
  import { gradeNow } from '../state/grades';
  import { descendants } from '../state/descendants.svelte';

  const below = $derived(descendants.sheet === people.sheet ? descendants.totals : null);
  const key = (name: string) => name.trim().toLowerCase();
  // People counted once over the tree: those whose names or aliases match, as names are compared,
  // are one person (and so are any matching one of them).
  const count = $derived.by(() => {
    const groups: string[][] = [
      ...people.list.map((p) => [p.name, ...p.aliases].map(key)),
      ...(below?.peopleKeys ?? []),
    ];
    const parent = groups.map((_, i) => i);
    const find = (i: number): number => (parent[i] === i ? i : (parent[i] = find(parent[i])));
    const owner = new Map<string, number>();
    groups.forEach((keys, i) => {
      for (const k of keys) {
        const j = owner.get(k);
        if (j === undefined) owner.set(k, i);
        else parent[find(i)] = find(j);
      }
    });
    return new Set(groups.map((_, i) => find(i))).size;
  });
  // The trim rule applied once over every person of the tree.
  const due = $derived(
    money(
      Number(trimmedSum([
        ...people.list.map(personDueCents).filter((c): c is bigint => c !== null),
        ...(below?.dueFigures ?? []).map((f) => BigInt(cents(f))),
      ])),
    ),
  );
  const overdue = $derived(
    money(
      Number(trimmedSum([
        ...people.list.map(personOverdueCents),
        ...(below?.overdueFigures ?? []).map((f) => BigInt(cents(f))),
      ])),
    ),
  );
  // The trim rule applied once over every person of the tree, of their own figures and the descendants'.
  const trimmed = (own: bigint[], theirs: string[] | undefined) =>
    money(Number(trimmedSum([...own, ...(theirs ?? []).map((f) => BigInt(cents(f)))])));
  const settled = $derived(trimmed(people.list.map(personSettledCents), below?.settledFigures));
  const open = $derived(trimmed(people.list.map(personOpenCents), below?.openFigures));
  const cutCents = $derived(personCutCents(pools.list, settings.values['pot'] ?? '', poolMemberRetired, poolMemberHeld));
  const cut = $derived(trimmed(people.list.map((p) => BigInt(cutCents.get(p.id) ?? 0)), below?.cutFigures));
  // Per grade: the due-totals of the people on it today (retired people left out), over the tree.
  const byGrade = $derived(
    [...new Set([...GRADES, ...Object.keys(below?.gradeDueTotals ?? {})])].map((grade) => {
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
  <span>Consolidated settled-total <strong data-testid="consolidated-settled-total">{figure(settled)}</strong></span>
  <span>Consolidated open-total <strong data-testid="consolidated-open-total">{figure(open)}</strong></span>
  <span>Consolidated cut total <strong data-testid="consolidated-cut-total">{figure(cut)}</strong></span>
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
