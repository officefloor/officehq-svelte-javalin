<script lang="ts">
  import { session } from '../session.svelte';
  import { getJson } from '../api/http';

  let filter = $state('');
  let lines = $state<string[]>([]);
  let error = $state('');
  let loading = $state(false);

  async function show(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (loading) return; // a second press before the first has answered
    error = '';
    lines = [];
    loading = true;
    try {
      const name = filter.trim();
      const query = name === '' ? '' : `?name=${encodeURIComponent(name)}`;
      const res = await getJson<{ lines: string[] }>(`/api/sheets/${encodeURIComponent(session.sheet)}/audit${query}`);
      lines = res.lines;
    } catch {
      error = 'The audit lines could not be read.';
    } finally {
      loading = false;
    }
  }
</script>

<section data-testid="audit-viewer">
  <h2>Audit</h2>
  <form onsubmit={show}>
    <label>
      Person
      <input data-testid="audit-filter" bind:value={filter} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="audit-show" disabled={loading}>Show</button>
  </form>
  {#if error}<p data-testid="audit-error">{error}</p>{/if}
  <ol>
    {#each lines as line, i (i)}
      <li data-testid="audit-line">{line}</li>
    {/each}
  </ol>
</section>
