<script lang="ts">
  // Search this sheet and every other sheet of its tree for people by name or alias.
  import { session } from '../session.svelte';
  import { searchTree, type Found } from '../search.svelte';

  let text = $state('');
  let found = $state<Found[] | null>(null);
  let error = $state('');
  let busy = false;

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (busy || session.sheet === null) return;
    busy = true;
    error = '';
    found = null;
    try {
      found = await searchTree(session.sheet, text);
    } catch {
      error = 'The search could not be run.';
    } finally {
      busy = false;
    }
  }
</script>

<section data-testid="tree-search">
  <h2>Search this sheet's tree</h2>
  <form onsubmit={submit}>
    <label>Name or alias <input data-testid="search-name" bind:value={text} oninput={() => (error = '')} /></label>
    <button type="submit" data-testid="search">Search</button>
    Found <strong data-testid="search-count">{found === null ? '' : found.length}</strong>
    {#if error}<p data-testid="search-error" role="alert">{error}</p>{/if}
  </form>
  {#if found !== null}
    <ul>
      {#each found as f, i (i)}
        <li data-testid="search-line">{f.sheet} {f.name} {f.dueTotal}</li>
      {/each}
    </ul>
  {/if}
</section>
