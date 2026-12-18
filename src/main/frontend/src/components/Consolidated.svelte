<script lang="ts">
  import { fig, showCents } from '../locale.svelte';
  import { getJson } from '../api/http';
  import { cents, formatCents } from '../money';
  import { session } from '../session.svelte';
  import { grades, type Grade } from './Rates.svelte';
  import { statuses } from './Summary.svelte';

  // Consolidated figures over the sheet and all its descendants (the sheets naming it as their
  // parent, and theirs in turn). The people count, due- and overdue-totals are the whole tree's, read
  // from the server (each person once across the tree; the trim applied once over the tree), and so
  // are the settled-, open- and cut totals (trimmed once over every person row's figure of the tree). Per
  // grade and per status: the sheet's own figures as this screen shows them, plus each descendant's. While the screen shows an as-of date, both are as of that
  // date: every sheet of the tree as it stood at the end of that day.
  let {
    sheetId,
    loaded,
    peopleCount,
    dueTotal,
    overdueTotal,
    settledTotal,
    openTotal,
    cutTotal,
    gradeRows,
    statusCounts,
  }: {
    sheetId: string;
    loaded: number; // bumped whenever the sheet is (re-)loaded: the descendants are re-read
    peopleCount: number; // the sheet's own people, retired included
    dueTotal: number; // the sheet's own due-total, in cents
    overdueTotal: number; // the sheet's own overdue-total, in cents
    settledTotal: number; // the sheet's own settled-total, in cents
    openTotal: number; // the sheet's own open-total, in cents
    cutTotal: number; // the sheet's own cut total, in cents
    gradeRows: { grade: Grade | undefined; due: number | null }[]; // the sheet's own people not retired: grade today and due-total
    statusCounts: Map<string, number>; // the sheet's own claims by status
  } = $props();

  type Figures = {
    peopleCount: number;
    dueTotal: string;
    overdueTotal: string;
    gradeDueTotals: Record<string, string>;
    statusCounts: Record<string, number>;
    treePeopleCount: number; // the whole tree, the sheet included: each person once
    treeDueTotal: string; // the whole tree, trimmed once over every person's figure
    treeOverdueTotal: string;
    treeSettledTotal: string; // the whole tree, trimmed once over every person's figure
    treeOpenTotal: string;
    treeCutTotal: string;
  };
  let below = $state<{
    sheetId: string;
    asof: string;
    people: number;
    due: number;
    overdue: number;
    gradeDues: Map<string, number>;
    statusCounts: Map<string, number>;
    treePeople: number;
    treeDue: number;
    treeOverdue: number;
    treeSettled: number;
    treeOpen: number;
    treeCut: number;
  } | null>(null);
  let error = $state('');

  $effect(() => {
    void loaded;
    // The tree's people, due- and overdue-totals are taken over the whole tree on the server (each
    // person once, trimmed once), so a change to the sheet's own figures re-reads them.
    void peopleCount;
    void dueTotal;
    void overdueTotal;
    void settledTotal;
    void openTotal;
    void cutTotal;
    const id = sheetId;
    const asof = session.asof;
    below = null;
    error = '';
    getJson<Figures>(`/api/sheets/${encodeURIComponent(id)}/consolidated`)
      .then((f) => {
        if (id === sheetId)
          below = {
            sheetId: id,
            asof,
            people: f.peopleCount,
            due: cents(f.dueTotal),
            overdue: cents(f.overdueTotal),
            gradeDues: new Map(Object.entries(f.gradeDueTotals ?? {}).map(([g, v]) => [g, cents(v)])),
            statusCounts: new Map(Object.entries(f.statusCounts ?? {})),
            treePeople: f.treePeopleCount,
            treeDue: cents(f.treeDueTotal),
            treeOverdue: cents(f.treeOverdueTotal),
            treeSettled: cents(f.treeSettledTotal),
            treeOpen: cents(f.treeOpenTotal),
            treeCut: cents(f.treeCutTotal),
          };
      })
      .catch(() => {
        if (id === sheetId) error = 'The consolidated figures could not be loaded.';
      });
  });

  // The descendants' part, once read for this sheet and the as-of date the screen shows now.
  const current = $derived(below && below.sheetId === sheetId && below.asof === session.asof ? below : null);
  // Per grade, the sheet's own people's due-totals (n/a as 0.00), by their grade today.
  const ownGradeDues = $derived.by(() => {
    const by = new Map<string, number>();
    for (const row of gradeRows) if (row.grade !== undefined) by.set(row.grade, (by.get(row.grade) ?? 0) + (row.due ?? 0));
    return by;
  });
</script>

<section data-testid="consolidated">
  <h3>Consolidated (this sheet and its descendants)</h3>
  {#if current}
    <span>People: <strong data-testid="consolidated-people-count">{current.treePeople}</strong></span>
    <span>Due: <strong data-testid="consolidated-due-total">{showCents(current.treeDue)}</strong></span>
    <span>Overdue: <strong data-testid="consolidated-overdue-total">{showCents(current.treeOverdue)}</strong></span>
    <span>Settled: <strong data-testid="consolidated-settled-total">{showCents(current.treeSettled)}</strong></span>
    <span>Open: <strong data-testid="consolidated-open-total">{showCents(current.treeOpen)}</strong></span>
    <span>Cuts: <strong data-testid="consolidated-cut-total">{showCents(current.treeCut)}</strong></span>
    {#each grades as g (g)}
      <span>Due {g}: <strong data-testid="consolidated-grade-{g}-due-total">{showCents((ownGradeDues.get(g) ?? 0) + (current.gradeDues.get(g) ?? 0))}</strong></span>
    {/each}
    {#each statuses as st (st)}
      <span>{st}: <strong data-testid="consolidated-status-{st}-count">{(statusCounts.get(st) ?? 0) + (current.statusCounts.get(st) ?? 0)}</strong></span>
    {/each}
  {/if}
  {#if error}<p data-testid="consolidated-error">{error}</p>{/if}
</section>

<style>
  section {
    display: flex;
    flex-wrap: wrap;
    gap: 1rem;
    align-items: baseline;
  }
  h3 {
    margin: 0;
    font-size: 1rem;
  }
</style>
