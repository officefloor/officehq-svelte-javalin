<script lang="ts">
  import { getJson } from '../api/http';

  // The audit viewer: the sheet's audit lines as the file holds them, newest first; with a name
  // in the filter, only the lines about that person (for one transferred here, then those from the sheet
  // they came from). It reads the file — it is not a second record.
  let { sheetId, loaded }: { sheetId: string; loaded: number } = $props();

  let filterInput = $state('');
  let lines = $state<string[]>([]);
  let error = $state('');
  let ticket = 0;

  // A new sheet load empties the list; the button reads it afresh.
  $effect(() => {
    void sheetId;
    void loaded;
    ticket++;
    lines = [];
    error = '';
  });

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    const mine = ++ticket;
    lines = [];
    error = '';
    const path = `/api/sheets/${encodeURIComponent(sheetId)}/audit?name=${encodeURIComponent(filterInput)}`;
    try {
      const list = await getJson<string[]>(path);
      if (mine === ticket) lines = list;
    } catch {
      if (mine === ticket) error = 'The audit lines could not be read.';
    }
  }
</script>

<section data-testid="audit-viewer">
  <h3>Audit</h3>
  <form data-testid="audit-form" onsubmit={submit}>
    <label>
      Person
      <input data-testid="audit-filter" bind:value={filterInput} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="audit-show">Show</button>
    {#if error}<p data-testid="audit-error">{error}</p>{/if}
  </form>
  <ol data-testid="audit-lines">
    {#each lines as line, i (i)}
      <li data-testid="audit-line">{line}</li>
    {/each}
  </ol>
</section>
