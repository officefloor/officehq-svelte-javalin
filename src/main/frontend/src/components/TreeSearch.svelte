<script lang="ts">
  import { getJson } from '../api/http';

  // Tree search: over this sheet and every other sheet of its tree, every person whose name or an
  // alias contains the typed text (case ignored), as "<sheet id> <name> (<grade>) <due-total>": this sheet's
  // people first in list order, then the other sheets' by sheet id.
  let { sheetId, loaded }: { sheetId: string; loaded: number } = $props();

  type Line = { sheet: string; name: string; dueTotal: string };

  let text = $state('');
  let lines = $state<Line[] | null>(null);
  let error = $state('');
  let searching = $state(false);

  // A new sheet (or a re-load) drops the old result.
  $effect(() => {
    void sheetId;
    void loaded;
    lines = null;
    error = '';
  });

  async function search(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (searching) return;
    const id = sheetId;
    lines = null;
    error = '';
    searching = true;
    try {
      const found = await getJson<Line[]>(
        `/api/sheets/${encodeURIComponent(id)}/search?q=${encodeURIComponent(text)}`,
      );
      if (id === sheetId) lines = found;
    } catch {
      if (id === sheetId) error = 'The search could not be made.';
    } finally {
      searching = false;
    }
  }
</script>

<section data-testid="tree-search">
  <h3>Search this sheet's tree</h3>
  <form onsubmit={search}>
    <input data-testid="search-name" bind:value={text} oninput={() => (error = '')} placeholder="Name or alias" />
    <button data-testid="search" type="submit" disabled={searching}>Search</button>
    <span>Found: <strong data-testid="search-count">{lines ? lines.length : ''}</strong></span>
  </form>
  {#if error}<p data-testid="search-error">{error}</p>{/if}
  {#if lines}
    <ul>
      {#each lines as line, i (i)}
        <li data-testid="search-line">{line.sheet} {line.name} {line.dueTotal}</li>
      {/each}
    </ul>
  {/if}
</section>

<style>
  form {
    display: flex;
    gap: 0.5rem;
    align-items: baseline;
  }
  h3 {
    margin: 0;
    font-size: 1rem;
  }
</style>
