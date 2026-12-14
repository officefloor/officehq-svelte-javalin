<script lang="ts">
  import { getJson } from '../api/http';
  import { csvValue, downloadCsv } from '../csv';

  let { sheet }: { sheet: string } = $props();

  let text = $state('');
  let lines = $state<string[]>([]);
  let count = $state('');
  let error = $state('');
  let searching = $state(false);

  /** List every person of the sheet's tree whose name or an alias contains the typed text. */
  async function search(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (searching) return;
    error = '';
    count = '';
    lines = [];
    searching = true;
    try {
      const res = await getJson<{ lines: string[] }>(
        `/api/sheets/${encodeURIComponent(sheet)}/search?q=${encodeURIComponent(text)}`,
      );
      lines = res.lines;
      count = String(res.lines.length);
    } catch {
      error = 'The search could not be run.';
    } finally {
      searching = false;
    }
  }

  let exportError = $state('');
  let exporting = $state(false);

  /** Download every person of the sheet's tree as a CSV file: this sheet first, then the others by sheet id. */
  async function exportTree(): Promise<void> {
    if (exporting) return;
    exportError = '';
    exporting = true;
    try {
      const res = await getJson<{ rows: string[][] }>(`/api/sheets/${encodeURIComponent(sheet)}/tree-export`);
      const lines = ['sheet,name,grade,due-total', ...res.rows.map((r) => r.map(csvValue).join(','))];
      downloadCsv(lines, `tree-${sheet}.csv`);
    } catch {
      exportError = 'The tree could not be exported.';
    } finally {
      exporting = false;
    }
  }
</script>

<section data-testid="tree-search">
  <h3>Search the tree</h3>
  <form onsubmit={search}>
    <label>Name or alias <input data-testid="search-name" bind:value={text} oninput={() => (error = '')} /></label>
    <button type="submit" data-testid="search" disabled={searching}>Search</button>
    Found <strong data-testid="search-count">{count}</strong>
    {#if error}<p data-testid="search-error" role="alert">{error}</p>{/if}
  </form>
  <button type="button" data-testid="export-tree" disabled={exporting} onclick={exportTree}>Export tree CSV</button>
  {#if exportError}<p data-testid="export-tree-error" role="alert">{exportError}</p>{/if}
  <ul>
    {#each lines as line, i (i)}
      <li data-testid="search-line">{line}</li>
    {/each}
  </ul>
</section>
