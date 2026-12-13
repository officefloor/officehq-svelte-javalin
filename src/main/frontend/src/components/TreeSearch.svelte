<script lang="ts">
  import { session } from '../session.svelte';
  import { getJson } from '../api/http';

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
  Found: <strong data-testid="search-count">{count}</strong>
  {#if error}<p data-testid="search-error" role="alert">{error}</p>{/if}
  <ul>
    {#each lines as line, i (i)}
      <li data-testid="search-line">{line}</li>
    {/each}
  </ul>
</section>
