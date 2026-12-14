<script lang="ts">
  import { getJson } from '../api/http';

  let { sheet }: { sheet: string } = $props();

  let from = $state('');
  let to = $state('');
  /** One line per person in list order: `<name> <then> <now>`, trimmed. */
  let lines = $state<string[]>([]);
  let error = $state('');
  let comparing = $state(false);

  async function compare(): Promise<void> {
    error = '';
    lines = [];
    comparing = true;
    try {
      const q = new URLSearchParams({ from: from.trim(), to: to.trim() });
      lines = await getJson<string[]>(`/api/sheets/${encodeURIComponent(sheet)}/snapshot-compare?${q}`);
    } catch {
      error = 'The snapshots could not be compared.';
    } finally {
      comparing = false;
    }
  }
</script>

<section data-testid="snapshot-compare-section">
  <h4>Compare snapshots</h4>
  <label>From <input type="text" placeholder="YYYY-MM-DD" data-testid="snapshot-from" bind:value={from} oninput={() => (error = '')} /></label>
  <label>To <input type="text" placeholder="YYYY-MM-DD" data-testid="snapshot-to" bind:value={to} oninput={() => (error = '')} /></label>
  <button type="button" data-testid="snapshot-compare" disabled={comparing} onclick={compare}>Compare</button>
  {#if error}<p data-testid="snapshot-compare-error" role="alert">{error}</p>{/if}
  <ul data-testid="snapshot-list">
    {#each lines as line, i (i)}
      <li data-testid="snapshot-line">{line}</li>
    {/each}
  </ul>
</section>
