<script lang="ts">
  import { getJson } from '../api/http';

  let { sheet }: { sheet: string } = $props();

  let filter = $state('');
  let lines = $state<string[]>([]);
  let error = $state('');
  let showing = $state(false);

  // Reads the sheet's lines from the audit file as it stands now: newest first, and with a name
  // in the filter only those about that person.
  async function show(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (showing) return; // a second press before the first has answered
    error = '';
    lines = [];
    showing = true;
    try {
      const query = new URLSearchParams({ filter });
      const res = await getJson<{ lines: string[] }>(`/api/sheets/${encodeURIComponent(sheet)}/audit?${query}`);
      lines = res.lines;
    } catch (e) {
      error = (e as Error).message;
    } finally {
      showing = false;
    }
  }
</script>

<section>
  <h2>Audit</h2>
  <form data-testid="audit-form" onsubmit={show}>
    <label>Person <input data-testid="audit-filter" bind:value={filter} oninput={() => (error = '')} /></label>
    <button type="submit" data-testid="audit-show" disabled={showing}>Show</button>
    {#if error}<p role="alert" data-testid="audit-error">{error}</p>{/if}
  </form>
  <ol>
    {#each lines as line, i (i)}
      <li data-testid="audit-line">{line}</li>
    {/each}
  </ol>
</section>
