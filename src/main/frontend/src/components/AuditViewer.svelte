<script lang="ts">
  import { getJson } from '../api/http';

  let { sheet }: { sheet: string } = $props();

  let filter = $state('');
  let lines = $state<string[]>([]);
  let error = $state('');
  let loading = $state(false);

  async function show(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (loading) return;
    error = '';
    lines = [];
    loading = true;
    try {
      const name = filter.trim();
      const query = name === '' ? '' : `?name=${encodeURIComponent(name)}`;
      lines = await getJson<string[]>(`/api/sheets/${encodeURIComponent(sheet)}/audit${query}`);
    } catch {
      error = 'Could not read the audit lines.';
    } finally {
      loading = false;
    }
  }
</script>

<section data-testid="audit-viewer">
  <h3>Audit</h3>
  <form data-testid="audit-form" onsubmit={show}>
    <label>
      Person
      <input data-testid="audit-filter" bind:value={filter} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="audit-show" disabled={loading}>Show</button>
    {#if error}<p data-testid="audit-error" role="alert">{error}</p>{/if}
  </form>
  <ol data-testid="audit-lines">
    {#each lines as line, i (i)}
      <li data-testid="audit-line">{line}</li>
    {/each}
  </ol>
</section>
