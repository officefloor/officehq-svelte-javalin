<script lang="ts">
  import { getJson } from '../api/http';

  let { sheet }: { sheet: string } = $props();

  let from = $state('');
  let to = $state('');
  let lines = $state<string[]>([]);
  let error = $state('');
  let loading = $state(false);

  /** Per person in list order, `<name> <then> <now>`, each line trimmed. */
  async function compare(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (loading) return;
    error = '';
    lines = [];
    loading = true;
    try {
      const query = new URLSearchParams({ from: from.trim(), to: to.trim() });
      lines = await getJson<string[]>(`/api/sheets/${encodeURIComponent(sheet)}/snapshot-compare?${query}`);
    } catch {
      error = 'Could not compare the snapshots: type the dates as yyyy-mm-dd.';
    } finally {
      loading = false;
    }
  }
</script>

<section data-testid="snapshot">
  <h3>Compare snapshots</h3>
  <form onsubmit={compare}>
    <label>From <input data-testid="snapshot-from" placeholder="yyyy-mm-dd" bind:value={from} /></label>
    <label>To <input data-testid="snapshot-to" placeholder="yyyy-mm-dd (blank: now)" bind:value={to} /></label>
    <button type="submit" data-testid="snapshot-compare" disabled={loading}>Compare</button>
  </form>
  {#if error}<p data-testid="snapshot-error" role="alert">{error}</p>{/if}
  <ol data-testid="snapshot-lines">
    {#each lines as line, i (i)}
      <li data-testid="snapshot-line">{line}</li>
    {/each}
  </ol>
</section>
