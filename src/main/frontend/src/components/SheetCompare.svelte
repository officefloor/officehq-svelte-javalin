<script lang="ts">
  import { getJson } from '../api/http';
  import { cents, formatCents } from '../money';

  let {
    sheet,
    grades,
  }: {
    sheet: string;
    /** This sheet's summary per grade: its due-total in cents. */
    grades: { grade: string; dueTotal: number }[];
  } = $props();

  let other = $state('');
  /** One line per grade of this sheet: `<grade> <this sheet's due-total> <the other sheet's>`. */
  let lines = $state<string[]>([]);
  let error = $state('');
  let comparing = $state(false);

  async function compare(): Promise<void> {
    error = '';
    lines = [];
    const id = other.trim();
    if (id === '') {
      error = 'Enter a sheet id to compare with.';
      return;
    }
    const mine = grades.map((g) => ({ grade: g.grade, dueTotal: g.dueTotal }));
    comparing = true;
    try {
      const loaded = await getJson<{ exists: boolean; gradeDueTotals: Record<string, string> }>(
        `/api/sheets/${encodeURIComponent(id)}/grade-totals`,
      );
      if (loaded.exists) {
        lines = mine.map((g) => {
          const theirs = loaded.gradeDueTotals[g.grade];
          return `${g.grade} ${formatCents(g.dueTotal)} ${formatCents(theirs === undefined ? 0 : cents(theirs))}`;
        });
      }
    } catch {
      error = 'The sheets could not be compared.';
    } finally {
      comparing = false;
    }
  }
</script>

<section data-testid="compare-section">
  <h4>Compare with another sheet</h4>
  <label>Sheet id <input type="text" data-testid="compare-sheet" bind:value={other} oninput={() => (error = '')} /></label>
  <button type="button" data-testid="compare" disabled={comparing} onclick={compare}>Compare</button>
  {#if error}<p data-testid="compare-error" role="alert">{error}</p>{/if}
  <ul data-testid="compare-list">
    {#each lines as line, i (i)}
      <li data-testid="compare-line">{line}</li>
    {/each}
  </ul>
</section>
