<script lang="ts">
  import { session } from '../session.svelte';
  import { getJson } from '../api/http';
  import { csvValue, downloadCsv } from '../csv';

  // Searches people by name or alias over the sheet's whole tree (its topmost ancestor and every
  // sheet below it). The result is cleared while a search runs and when another sheet is loaded.
  let text = $state('');
  let lines = $state<string[]>([]);
  let count = $state('');
  let error = $state('');
  let running = false;

  $effect(() => {
    void session.loadCount;
    lines = [];
    count = '';
    error = '';
  });

  // Downloads the people of the whole tree as a CSV file: this sheet's first, then the others by id.
  let exportError = $state('');
  async function exportTree(): Promise<void> {
    exportError = '';
    const sheet = session.sheet;
    try {
      const res = await getJson<{ rows: string[][] }>(`/api/sheets/${encodeURIComponent(sheet)}/tree-export`);
      const lines = ['sheet,name,grade,due-total', ...res.rows.map((r) => r.map(csvValue).join(','))];
      downloadCsv(lines, `${sheet}-tree.csv`);
    } catch {
      exportError = 'Could not export the tree.';
    }
  }

  async function search(): Promise<void> {
    if (running) return;
    running = true;
    lines = [];
    count = '';
    error = '';
    const sheet = session.sheet;
    try {
      const res = await getJson<{ lines: string[] }>(
        `/api/sheets/${encodeURIComponent(sheet)}/tree-search?q=${encodeURIComponent(text)}`);
      if (session.sheet === sheet) {
        lines = res.lines;
        count = String(res.lines.length);
      }
    } catch {
      error = 'Could not search the tree.';
    } finally {
      running = false;
    }
  }
</script>

<section data-testid="tree-search">
  <label>Search the tree <input data-testid="search-name" bind:value={text} oninput={() => (error = '')} /></label>
  <button type="button" data-testid="search" onclick={search}>Search</button>
  <button type="button" data-testid="export-tree" onclick={exportTree}>Export tree (CSV)</button>
  {#if exportError}<p data-testid="export-tree-error" role="alert">{exportError}</p>{/if}
  Found: <strong data-testid="search-count">{count}</strong>
  {#if error}<p data-testid="search-error" role="alert">{error}</p>{/if}
  <ul>
    {#each lines as line, i (i)}
      <li data-testid="search-line">{line}</li>
    {/each}
  </ul>
</section>
