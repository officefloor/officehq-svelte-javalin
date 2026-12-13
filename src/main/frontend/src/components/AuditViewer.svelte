<script lang="ts">
  import { getJson } from '../api/http';

  let { sheet }: { sheet: string } = $props();

  /** The audit lines shown, newest first, as the file holds them. */
  let lines = $state<string[]>([]);
  let filter = $state('');
  let error = $state('');
  let showing = $state(false);

  async function show(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    error = '';
    lines = [];
    showing = true;
    try {
      lines = await getJson<string[]>(
        `/api/sheets/${encodeURIComponent(sheet)}/audit?name=${encodeURIComponent(filter)}`,
      );
    } catch {
      error = 'The audit lines could not be read.';
    } finally {
      showing = false;
    }
  }
</script>

<section data-testid="audit-viewer">
  <h4>Audit</h4>
  <form data-testid="audit-form" onsubmit={show} oninput={() => (error = '')}>
    <label>Person <input data-testid="audit-filter" placeholder="All" bind:value={filter} /></label>
    <button type="submit" data-testid="audit-show" disabled={showing}>Show</button>
    {#if error}<p data-testid="audit-error" role="alert">{error}</p>{/if}
  </form>
  <ul data-testid="audit-list">
    {#each lines as line, i (i)}
      <li data-testid="audit-line">{line}</li>
    {/each}
  </ul>
</section>
