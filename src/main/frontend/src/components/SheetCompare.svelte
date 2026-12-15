<script lang="ts">
  import { getJson } from '../api/http';
  import { cents, money } from '../claims.svelte';
  import { gradeFigures } from '../figures.svelte';

  type GradeDueTotals = { exists: boolean; gradeDueTotals: Record<string, string> };

  let otherInput = $state('');
  /** The other sheet's per-grade due-totals in cents, once read (null: none read, or it does not exist). */
  let other = $state<Record<string, number> | null>(null);
  let error = $state('');
  let loading = $state(false);

  /** Per grade of this sheet: `<grade> <this sheet's summary due-total> <the other sheet's>`. */
  const lines = $derived(
    other === null
      ? []
      : gradeFigures().map(({ grade, due }) => `${grade} ${money(due)} ${money(other?.[grade] ?? 0)}`),
  );

  async function compare(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (loading) return;
    error = '';
    other = null;
    const id = otherInput.trim();
    if (id === '') {
      error = 'Type the id of the sheet to compare with.';
      return;
    }
    loading = true;
    try {
      const r = await getJson<GradeDueTotals>(`/api/sheets/${encodeURIComponent(id)}/grade-due-totals`);
      other = r.exists ? Object.fromEntries(Object.entries(r.gradeDueTotals).map(([g, d]) => [g, cents(d)])) : null;
    } catch {
      error = 'Could not compare with that sheet.';
    } finally {
      loading = false;
    }
  }
</script>

<section data-testid="compare-section">
  <h3>Compare with another sheet</h3>
  <form onsubmit={compare}>
    <label>Sheet id <input data-testid="compare-sheet" bind:value={otherInput} oninput={() => (error = '')} /></label>
    <button type="submit" data-testid="compare" disabled={loading}>Compare</button>
  </form>
  {#if error}<p data-testid="compare-error" role="alert">{error}</p>{/if}
  <ol data-testid="compare-lines">
    {#each lines as line, i (i)}
      <li data-testid="compare-line">{line}</li>
    {/each}
  </ol>
</section>
