<script lang="ts">
  import { getJson } from '../api/http';

  let { sheet }: { sheet: string } = $props();

  type Line = { sheet: string; id: number; name: string; dueTotal: string; grade: string | null };

  let text = $state('');
  let lines = $state<Line[]>([]);
  let count = $state<number | null>(null);
  let error = $state('');
  let searching = $state(false);

  /** Lists, over this sheet and the other sheets of its tree, the people whose name or an alias
   *  contains the text (case ignored): this sheet's first in list order, then the others' by sheet id. */
  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (searching) return;
    error = '';
    count = null;
    lines = [];
    searching = true;
    try {
      const found = await getJson<Line[]>(
        `/api/sheets/${encodeURIComponent(sheet)}/search?text=${encodeURIComponent(text)}`,
      );
      lines = found;
      count = found.length;
    } catch {
      error = 'Could not search the sheet\'s tree.';
    } finally {
      searching = false;
    }
  }
</script>

<section data-testid="tree-search">
  <h3>Search the tree</h3>
  <form onsubmit={submit}>
    <input data-testid="search-name" bind:value={text} oninput={() => (error = '')} placeholder="Name or alias" />
    <button type="submit" data-testid="search" disabled={searching}>Search</button>
    {#if count !== null}<span>Found <strong data-testid="search-count">{count}</strong></span>{/if}
  </form>
  {#if error}<p data-testid="search-error" role="alert">{error}</p>{/if}
  <ul>
    {#each lines as l (`${l.sheet}/${l.id}`)}
      <li data-testid="search-line">{l.sheet} {l.grade ? `${l.name} (${l.grade})` : l.name} {l.dueTotal}</li>
    {/each}
  </ul>
</section>
