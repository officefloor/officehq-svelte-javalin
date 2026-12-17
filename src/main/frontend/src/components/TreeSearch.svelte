<script lang="ts">
  import { getJson } from '../api/http';
  import { csvValue, downloadCsv } from '../csv';

  let { sheet }: { sheet: string } = $props();

  type TreePerson = { sheet: string; name: string; grade: string; dueTotal: string };

  let exportError = $state('');

  // Download every person of the tree: this sheet's first in list order, then the other sheets'
  // by sheet id.
  async function exportTree(): Promise<void> {
    exportError = '';
    try {
      const rows = await getJson<TreePerson[]>(`/api/sheets/${encodeURIComponent(sheet)}/tree-people`);
      const lines = ['sheet,name,grade,due-total'];
      for (const r of rows) lines.push([r.sheet, r.name, r.grade, r.dueTotal].map(csvValue).join(','));
      downloadCsv(lines, `tree-${sheet}.csv`);
    } catch (e) {
      exportError = (e as Error).message;
    }
  }

  type Hit = { sheet: string; personId: number; name: string; dueTotal: string };

  let text = $state('');
  let hits = $state<Hit[] | null>(null);
  let error = $state('');
  let searching = $state(false);

  // Every person of this sheet and the other sheets of its tree whose name or an alias contains
  // the text (case ignored): this sheet's first in list order, then the others' by sheet id.
  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (searching) return; // a second press before the first has answered
    error = '';
    hits = null;
    searching = true;
    try {
      hits = await getJson<Hit[]>(`/api/sheets/${encodeURIComponent(sheet)}/search?q=${encodeURIComponent(text)}`);
    } catch (e) {
      error = (e as Error).message;
    } finally {
      searching = false;
    }
  }
</script>

<section data-testid="tree-search">
  <h2>Search the tree</h2>
  <form onsubmit={submit}>
    <label>Name <input data-testid="search-name" bind:value={text} oninput={() => (error = '')} /></label>
    <button type="submit" data-testid="search" disabled={searching}>Search</button>
    <span>Found <strong data-testid="search-count">{hits === null ? '' : hits.length}</strong></span>
    {#if error}<p role="alert" data-testid="search-error">{error}</p>{/if}
  </form>
  <button type="button" data-testid="export-tree" onclick={exportTree}>Export tree CSV</button>
  {#if exportError}<p role="alert" data-testid="export-tree-error">{exportError}</p>{/if}
  {#if hits !== null}
    <ul>
      {#each hits as hit (`${hit.sheet}/${hit.personId}`)}
        <li data-testid="search-line">{hit.sheet} {hit.name} {hit.dueTotal}</li>
      {/each}
    </ul>
  {/if}
</section>
