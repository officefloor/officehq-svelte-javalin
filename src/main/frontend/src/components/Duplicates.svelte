<script lang="ts">
  import { session } from '../session.svelte';
  import { getJson } from '../api/http';

  let lines = $state<string[]>([]);
  let error = $state('');
  let loading = $state(false);

  async function show(): Promise<void> {
    if (loading) return; // a second press before the first has answered
    error = '';
    lines = [];
    loading = true;
    try {
      const res = await getJson<{ lines: string[] }>(`/api/sheets/${encodeURIComponent(session.sheet)}/duplicates`);
      lines = res.lines;
    } catch {
      error = 'The duplicate claims could not be read.';
    } finally {
      loading = false;
    }
  }
</script>

<section data-testid="dups">
  <h2>Duplicate claims</h2>
  <button type="button" data-testid="dups-show" disabled={loading} onclick={show}>Show</button>
  {#if error}<p data-testid="dups-error">{error}</p>{/if}
  <ol>
    {#each lines as line, i (i)}
      <li data-testid="dup-line">{line}</li>
    {/each}
  </ol>
</section>
