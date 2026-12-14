<script lang="ts">
  import { getJson } from '../api/http';

  let { sheet }: { sheet: string } = $props();

  let lines = $state<string[]>([]);
  let error = $state('');
  let loading = $state(false);

  async function show(): Promise<void> {
    if (loading) return;
    error = '';
    lines = [];
    loading = true;
    try {
      lines = await getJson<string[]>(`/api/sheets/${encodeURIComponent(sheet)}/duplicates`);
    } catch {
      error = 'Could not read the duplicate claims.';
    } finally {
      loading = false;
    }
  }
</script>

<section data-testid="dups">
  <h3>Duplicate claims</h3>
  <button type="button" data-testid="dups-show" disabled={loading} onclick={show}>Show</button>
  {#if error}<p data-testid="dups-error" role="alert">{error}</p>{/if}
  <ol data-testid="dup-lines">
    {#each lines as line, i (i)}
      <li data-testid="dup-line">{line}</li>
    {/each}
  </ol>
</section>
