<script lang="ts">
  import { session } from '../session.svelte';
  import { getJson } from '../api/http';
  import { cents, gradeDueCents, money, people, type Grade } from '../people.svelte';

  const grades = $derived(people.grades);

  let other = $state('');
  let lines = $state<string[]>([]);
  let error = $state('');
  let loading = $state(false);

  // One line per grade of this sheet: "<grade> <this sheet's summary due-total> <the other's>",
  // 0.00 for a grade the other sheet has no one on; a sheet never loaded gives no lines.
  async function compare(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (loading) return; // a second press before the first has answered
    error = '';
    lines = [];
    const id = other.trim();
    if (id === '') {
      error = 'Type the id of the sheet to compare with.';
      return;
    }
    loading = true;
    try {
      const res = await getJson<{ exists: boolean; gradeDueTotals: Record<string, string> }>(
        `/api/sheets/${encodeURIComponent(id)}/grade-due-totals`,
      );
      lines = res.exists
        ? grades.map((g) => `${g} ${money(gradeDueCents(g, session.today))} ${money(cents(res.gradeDueTotals[g] ?? '0.00'))}`)
        : [];
    } catch {
      error = 'The sheets could not be compared.';
    } finally {
      loading = false;
    }
  }
</script>

<section data-testid="sheet-compare">
  <h2>Compare with another sheet</h2>
  <form onsubmit={compare}>
    <label>Sheet id <input data-testid="compare-sheet" bind:value={other} oninput={() => (error = '')} /></label>
    <button type="submit" data-testid="compare" disabled={loading}>Compare</button>
  </form>
  {#if error}<p data-testid="compare-error">{error}</p>{/if}
  <ol>
    {#each lines as line, i (i)}
      <li data-testid="compare-line">{line}</li>
    {/each}
  </ol>
</section>
