<script lang="ts">
  import { session } from '../session.svelte';
  import { getJson } from '../api/http';

  // Searches this sheet and every other sheet of its tree for people whose name or an alias
  // contains the text (case ignored); one line per person as "<sheet id> <name> <due-total>".
  let text = $state('');
  let lines = $state<string[]>([]);
  let count = $state('');
  let error = $state('');
  let loading = $state(false);

  async function search(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (loading) return;
    error = '';
    count = '';
    lines = [];
    loading = true;
    try {
      const res = await getJson<{ lines: string[] }>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/search?q=${encodeURIComponent(text)}`,
      );
      lines = res.lines;
      count = String(res.lines.length);
    } catch {
      error = 'The search could not be run.';
    } finally {
      loading = false;
    }
  }

  // Downloads every person of the tree as CSV: this sheet first in list order, then the other
  // sheets of the tree by sheet id, each line "<sheet>,<name>,<grade>,<due-total>".
  let exporting = $state(false);
  let exportError = $state('');

  function csvValue(v: string): string {
    return /[",\r\n]/.test(v) ? `"${v.replaceAll('"', '""')}"` : v;
  }

  async function exportTree(): Promise<void> {
    if (exporting) return;
    exportError = '';
    exporting = true;
    try {
      const res = await getJson<{ rows: string[][] }>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/tree-export`,
      );
      const lines = ['sheet,name,grade,due-total', ...res.rows.map((r) => r.map(csvValue).join(','))];
      const url = URL.createObjectURL(new Blob([lines.join('\n') + '\n'], { type: 'text/csv' }));
      const a = document.createElement('a');
      a.href = url;
      a.download = `tree-${session.sheet}.csv`;
      a.click();
      setTimeout(() => URL.revokeObjectURL(url), 0);
    } catch {
      exportError = 'The tree could not be exported.';
    } finally {
      exporting = false;
    }
  }
</script>

<section data-testid="tree-search">
  <h2>Search the tree</h2>
  <form onsubmit={search}>
    <label>
      Name or alias
      <input data-testid="search-name" bind:value={text} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="search" disabled={loading}>Search</button>
    <span>Found <strong data-testid="search-count">{count}</strong></span>
  </form>
  {#if error}<p data-testid="search-error">{error}</p>{/if}
  <button type="button" data-testid="export-tree" disabled={exporting} onclick={exportTree}>Export tree people (CSV)</button>
  {#if exportError}<p data-testid="export-tree-error">{exportError}</p>{/if}
  <ol>
    {#each lines as line, i (i)}
      <li data-testid="search-line">{line}</li>
    {/each}
  </ol>
</section>
