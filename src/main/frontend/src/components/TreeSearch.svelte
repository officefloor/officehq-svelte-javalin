<script lang="ts">
  import { getJson } from '../api/http';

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
</script>

<section data-testid="tree-search">
  <h3>Search the tree</h3>
  <form onsubmit={search}>
    <label>Name or alias <input data-testid="search-name" bind:value={text} oninput={() => (error = '')} /></label>
    <button type="submit" data-testid="search" disabled={searching}>Search</button>
    Found <strong data-testid="search-count">{count}</strong>
    {#if error}<p data-testid="search-error" role="alert">{error}</p>{/if}
  </form>
  <ul>
    {#each lines as line, i (i)}
      <li data-testid="search-line">{line}</li>
    {/each}
  </ul>
</section>
