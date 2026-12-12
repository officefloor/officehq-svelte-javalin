<script lang="ts">
  // This sheet compared with another: per grade of this sheet, `<grade> <this sheet's summary
  // due-total> <the other sheet's>`, 0.00 for a grade the other sheet has no one on. A sheet that
  // does not exist gives no lines.
  import { summaryByGrade } from '../state/summary';
  import { getJson, HttpError } from '../api/http';

  let otherInput = $state('');
  // The other sheet's due-total per grade as last read; null before the first comparison, while
  // one is being read, and when the other sheet does not exist.
  let other = $state<Record<string, string> | null>(null);
  let compareError = $state('');
  let seq = 0;

  const lines = $derived(
    other === null ? [] : summaryByGrade().map((g) => `${g.grade} ${g.due} ${other?.[g.grade] ?? '0.00'}`),
  );

  async function compare(): Promise<void> {
    const id = otherInput.trim();
    const mine = ++seq;
    other = null;
    compareError = '';
    if (!id) return;
    try {
      const totals = await getJson<Record<string, string>>(`/api/sheets/${encodeURIComponent(id)}/grade-totals`);
      if (mine === seq) other = totals;
    } catch (e) {
      if (mine === seq && !(e instanceof HttpError && e.status === 404)) compareError = 'Could not read the other sheet.';
    }
  }
</script>

<section data-testid="sheet-compare-section">
  <h2>Compare with another sheet</h2>
  <label>
    Sheet id
    <input type="text" data-testid="compare-sheet" bind:value={otherInput} oninput={() => (compareError = '')} />
  </label>
  <button type="button" data-testid="compare" onclick={compare}>Compare</button>
  {#if compareError}<p data-testid="compare-error" role="alert">{compareError}</p>{/if}
  <ul>
    {#each lines as line (line)}
      <li data-testid="compare-line">{line}</li>
    {/each}
  </ul>
</section>
