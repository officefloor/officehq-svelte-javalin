<script lang="ts">
  import { session } from '../session.svelte';
  import { getJson } from '../api/http';

  // Compares the SNAPSHOT lines kept for two of the sheet's days: per person in list order,
  // "name then now" (the to-date left blank compares with each person's due-total now).
  // The result is cleared while a comparison runs and when another sheet is loaded.
  let from = $state('');
  let to = $state('');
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
      const res = await getJson<{ lines: string[] }>(
        `/api/sheets/${encodeURIComponent(sheet)}/snapshot-compare?from=${encodeURIComponent(from)}&to=${encodeURIComponent(to)}`);
      if (session.sheet === sheet) lines = res.lines;
    } catch {
      error = 'Could not compare the snapshots.';
    } finally {
      running = false;
    }
  }
</script>

<section data-testid="snapshot-compare-section">
  <label>Snapshot from <input data-testid="snapshot-from" placeholder="yyyy-mm-dd" bind:value={from} oninput={() => (error = '')} /></label>
  <label>to <input data-testid="snapshot-to" placeholder="yyyy-mm-dd (blank: now)" bind:value={to} oninput={() => (error = '')} /></label>
  <button type="button" data-testid="snapshot-compare" onclick={compare}>Compare snapshots</button>
  {#if error}<p data-testid="snapshot-error" role="alert">{error}</p>{/if}
  <ul>
    {#each lines as line, i (i)}
      <li data-testid="snapshot-line">{line}</li>
    {/each}
  </ul>
</section>
