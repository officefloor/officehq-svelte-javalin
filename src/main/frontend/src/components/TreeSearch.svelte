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
  <ol>
    {#each lines as line, i (i)}
      <li data-testid="search-line">{line}</li>
    {/each}
  </ol>
</section>
