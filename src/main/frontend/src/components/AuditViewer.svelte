<script lang="ts">
  import { getJson } from '../api/http';
  import { session } from '../session.svelte';

  // The audit viewer reads back what the audit file holds for this sheet (newest first); it records nothing.
  let filter = $state('');
  let lines = $state<string[]>([]);
  let error = $state('');
  let run = 0; // only the answer to the latest press is shown

  async function show(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    const sheet = session.sheet;
    if (!sheet) return;
    const mine = ++run;
    error = '';
    lines = [];
    const name = filter.trim();
    try {
      const list = await getJson<string[]>(
        `/api/sheets/${encodeURIComponent(sheet)}/audit` + (name ? `?name=${encodeURIComponent(name)}` : ''),
      );
      if (mine === run && session.sheet === sheet) lines = list;
    } catch {
      if (mine === run) error = 'The audit could not be read.';
    }
  }
</script>

<section data-testid="audit-viewer">
  <h2>Audit</h2>
  <form data-testid="audit-form" onsubmit={show}>
    <label>Name <input data-testid="audit-filter" bind:value={filter} oninput={() => (error = '')} /></label>
    <button type="submit" data-testid="audit-show">Show</button>
    {#if error}<p data-testid="audit-error" role="alert">{error}</p>{/if}
  </form>
  <ol data-testid="audit-lines">
    {#each lines as line, i (i)}
      <li data-testid="audit-line">{line}</li>
    {/each}
  </ol>
</section>
