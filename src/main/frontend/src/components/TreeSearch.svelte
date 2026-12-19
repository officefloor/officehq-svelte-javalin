<script lang="ts">
  import { session } from '../state/session.svelte';
  import { searchTree, treePeople, type SearchLine } from '../api/search';
  import { downloadCsv } from '../lib/csv';

  const sheet = session.sheet;

  let text = $state('');
  let lines = $state<SearchLine[]>([]);
  let count = $state<number | null>(null);
  let error = $state('');
  let loading = $state(false);

  async function search(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    error = '';
    count = null;
    lines = [];
    loading = true;
    try {
      lines = await searchTree(sheet, text);
      count = lines.length;
    } catch {
      error = 'Could not search the tree.';
    } finally {
      loading = false;
    }
  }

  let exportError = $state('');

  /** Download the people of the whole tree as a CSV file. */
  async function exportTree(): Promise<void> {
    exportError = '';
    try {
      const people = await treePeople(sheet);
      downloadCsv([['sheet', 'name', 'grade', 'due-total'],
        ...people.map((p) => [p.sheet, p.name, p.grade, p.dueTotal])], `tree-${sheet}.csv`);
    } catch {
      exportError = 'Could not export the tree.';
    }
  }
</script>

<section data-testid="tree-search">
  <h3>Search the tree</h3>
  <form onsubmit={search} oninput={() => (error = '')}>
    <label>
      Name or alias
      <input data-testid="search-name" bind:value={text} />
    </label>
    <button type="submit" data-testid="search" disabled={loading}>Search</button>
    <span>Found <span data-testid="search-count">{count ?? ''}</span></span>
    {#if error}<p data-testid="search-error" role="alert">{error}</p>{/if}
  </form>
  <button type="button" data-testid="export-tree" onclick={exportTree}>Export tree CSV</button>
  {#if exportError}<p data-testid="export-tree-error" role="alert">{exportError}</p>{/if}
  <ol data-testid="search-lines">
    {#each lines as line, i (i)}
      <li data-testid="search-line">{line.sheet} {line.name} {line.dueTotal}</li>
    {/each}
  </ol>
</section>
