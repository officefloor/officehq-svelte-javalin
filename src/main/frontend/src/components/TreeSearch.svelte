<script lang="ts">
  import { searchTree, type TreeSearchHit } from '../api/sheets';

  // Search over the sheet and every other sheet of its tree: every person whose name or an alias
  // contains the typed text (case ignored), one line per person as <sheet id> <name> (<grade today>) <due-total>.
  let { sheetId }: { sheetId: string } = $props();

  let text = $state('');
  let hits = $state<TreeSearchHit[]>([]);
  // The number of lines found; blank while a search runs (and before the first).
  let count = $state('');
  let searching = $state(false);
  let error = $state('');

  async function search(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (searching) return;
    count = '';
    error = '';
    hits = [];
    searching = true;
    try {
      const found = await searchTree(sheetId, text);
      hits = found;
      count = String(found.length);
    } catch {
      error = 'Could not search the sheet tree.';
    } finally {
      searching = false;
    }
  }
</script>

<section data-testid="search-section">
  <h3>Search the tree</h3>
  <form data-testid="search-form" onsubmit={search}>
    <label>
      Name or alias
      <input data-testid="search-name" bind:value={text} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="search" disabled={searching}>Search</button>
    <span>Found <strong data-testid="search-count">{count}</strong></span>
    {#if error}
      <p role="alert" data-testid="search-error">{error}</p>
    {/if}
  </form>
  <ul data-testid="search-results">
    {#each hits as hit (`${hit.sheet}/${hit.id}`)}
      <li data-testid="search-line">{hit.sheet} {hit.name} ({hit.grade}) {hit.dueTotal}</li>
    {/each}
  </ul>
</section>
