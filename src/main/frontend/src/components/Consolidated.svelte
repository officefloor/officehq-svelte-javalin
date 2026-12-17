<script lang="ts">
  import { getJson } from '../api/http';
  import { cents, formatCents } from '../money';

  // Consolidated figures over the sheet and all its descendants (the sheets naming it as their
  // parent, and theirs in turn): the sheet's own figures as this screen shows them, plus each
  // descendant's as that sheet shows it, read from the server.
  let {
    sheetId,
    loaded,
    peopleCount,
    dueTotal,
    overdueTotal,
  }: {
    sheetId: string;
    loaded: number; // bumped whenever the sheet is (re-)loaded: the descendants are re-read
    peopleCount: number; // the sheet's own people, retired included
    dueTotal: number; // the sheet's own due-total, in cents
    overdueTotal: number; // the sheet's own overdue-total, in cents
  } = $props();

  type Figures = { peopleCount: number; dueTotal: string; overdueTotal: string };
  let below = $state<{ sheetId: string; people: number; due: number; overdue: number } | null>(null);
  let error = $state('');

  $effect(() => {
    void loaded;
    const id = sheetId;
    below = null;
    error = '';
    getJson<Figures>(`/api/sheets/${encodeURIComponent(id)}/consolidated`)
      .then((f) => {
        if (id === sheetId) below = { sheetId: id, people: f.peopleCount, due: cents(f.dueTotal), overdue: cents(f.overdueTotal) };
      })
      .catch(() => {
        if (id === sheetId) error = 'The consolidated figures could not be loaded.';
      });
  });

  const current = $derived(below && below.sheetId === sheetId ? below : null);
</script>

<section data-testid="consolidated">
  <h3>Consolidated (this sheet and its descendants)</h3>
  {#if current}
    <span>People: <strong data-testid="consolidated-people-count">{peopleCount + current.people}</strong></span>
    <span>Due: <strong data-testid="consolidated-due-total">{formatCents(dueTotal + current.due)}</strong></span>
    <span>Overdue: <strong data-testid="consolidated-overdue-total">{formatCents(overdueTotal + current.overdue)}</strong></span>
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
