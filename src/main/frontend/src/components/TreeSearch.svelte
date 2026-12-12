<script lang="ts">
  // Searching the loaded sheet's tree (this sheet and every other sheet of its tree) for people
  // whose name or an alias contains the typed text, case ignored.
  import { getJson } from '../api/http';
  import { session } from '../state/session.svelte';
  import { downloadCsv } from '../csv';

  type Line = { sheet: string; name: string; grade: string | null; dueTotal: string };

  let text = $state('');
  let lines = $state<Line[]>([]);
  // The number of lines found; blank while a search runs (or before the first).
  let count = $state('');
  let error = $state('');
  // Each search's number: only the latest one's answer is shown.
  let seq = 0;

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    const mine = ++seq;
    error = '';
    count = '';
    lines = [];
    try {
      const found = await getJson<Line[]>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/search?q=${encodeURIComponent(text)}`,
      );
      if (mine !== seq) return;
      lines = found;
      count = String(found.length);
    } catch {
      if (mine === seq) error = 'Could not search the tree.';
    }
  }

  let exportError = $state('');

  /** Downloads every person of the tree as a CSV file: this sheet's people first in list order,
   *  then the other sheets' by sheet id, each with their grade and due-total as their sheet shows. */
  async function exportTree(): Promise<void> {
    exportError = '';
    try {
      const found = await getJson<Line[]>(`/api/sheets/${encodeURIComponent(session.sheet)}/search?q=`);
      const rows = [['sheet', 'name', 'grade', 'due-total']];
      for (const line of found) rows.push([line.sheet, line.name, line.grade ?? '', line.dueTotal]);
      downloadCsv(rows, 'tree.csv');
    } catch {
      exportError = 'Could not export the tree.';
    }
  }
</script>

<section data-testid="search-section">
  <h2>Search the tree</h2>
  <form data-testid="search-form" onsubmit={submit}>
    <label>
      Name or alias contains
      <input data-testid="search-name" bind:value={text} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="search">Search</button>
    Found: <strong data-testid="search-count">{count}</strong>
    {#if error}<p data-testid="search-error" role="alert">{error}</p>{/if}
  </form>
  <button type="button" data-testid="export-tree" onclick={exportTree}>Export tree CSV</button>
  {#if exportError}<p data-testid="export-tree-error" role="alert">{exportError}</p>{/if}
  <ul>
    {#each lines as line, i (i)}
      <li data-testid="search-line">{line.sheet} {line.grade ? `${line.name} (${line.grade})` : line.name} {line.dueTotal}</li>
    {/each}
  </ul>
</section>
