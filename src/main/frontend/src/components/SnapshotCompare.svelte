<script lang="ts">
  import { session } from '../session.svelte';
  import { getJson } from '../api/http';

  let from = $state('');
  let to = $state('');
  let lines = $state<string[]>([]);
  let error = $state('');
  let loading = $state(false);

  async function compare(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (loading) return; // a second press before the first has answered
    error = '';
    lines = [];
    const a = from.trim();
    const b = to.trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(a) || (b !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(b))) {
      error = 'Type a date as yyyy-mm-dd.';
      return;
    }
    loading = true;
    try {
      const query = new URLSearchParams({ from: a, to: b });
      const res = await getJson<{ lines: string[] }>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/snapshots/compare?${query}`,
      );
      lines = res.lines;
    } catch {
      error = 'The snapshots could not be compared.';
    } finally {
      loading = false;
    }
  }
</script>

<section data-testid="snapshots">
  <h2>Compare snapshots</h2>
  <form onsubmit={compare}>
    <label>From <input data-testid="snapshot-from" bind:value={from} oninput={() => (error = '')} placeholder="yyyy-mm-dd" /></label>
    <label>To <input data-testid="snapshot-to" bind:value={to} oninput={() => (error = '')} placeholder="yyyy-mm-dd (blank: now)" /></label>
    <button type="submit" data-testid="snapshot-compare" disabled={loading}>Compare</button>
  </form>
  {#if error}<p data-testid="snapshot-error">{error}</p>{/if}
  <ol>
    {#each lines as line, i (i)}
      <li data-testid="snapshot-line">{line}</li>
    {/each}
  </ol>
</section>
