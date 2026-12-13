<script lang="ts">
  import { grades } from '../grades.svelte';
  import { session } from '../session.svelte';
  import { getJson } from '../api/http';
  import { gradeDueCents } from '../totals.svelte';
  import { showHundredths } from '../rates.svelte';

  // Compares this sheet with another: per grade of this sheet, "grade this other", each the
  // summary's due-total for the grade (0.00 for a grade the other sheet has no one on). A sheet
  // not in the store gives no lines. The result is cleared while a comparison runs and when
  // another sheet is loaded.
  let other = $state('');
  let lines = $state<string[]>([]);
  let error = $state('');
  let running = false;

  $effect(() => {
    void session.loadCount;
    lines = [];
    error = '';
  });

  async function compare(): Promise<void> {
    if (running) return;
    running = true;
    lines = [];
    error = '';
    const sheet = session.sheet;
    try {
      const res = await getJson<{ exists: boolean; gradeDue: Record<string, string> }>(
        `/api/sheets/${encodeURIComponent(sheet)}/compare/${encodeURIComponent(other.trim())}`);
      if (session.sheet !== sheet) return;
      lines = res.exists
        ? grades.list.map((g) => `${g} ${showHundredths(gradeDueCents(g))} ${res.gradeDue[g] ?? '0.00'}`)
        : [];
    } catch {
      error = 'Could not compare the sheets.';
    } finally {
      running = false;
    }
  }
</script>

<section data-testid="compare-section">
  <label>Compare with sheet <input data-testid="compare-sheet" bind:value={other} oninput={() => (error = '')} /></label>
  <button type="button" data-testid="compare" onclick={compare}>Compare sheets</button>
  {#if error}<p data-testid="compare-error" role="alert">{error}</p>{/if}
  <ul>
    {#each lines as line, i (i)}
      <li data-testid="compare-line">{line}</li>
    {/each}
  </ul>
</section>
