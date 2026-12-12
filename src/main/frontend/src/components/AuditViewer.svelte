<script lang="ts">
  import { getJson } from '../api/http';
  import { session } from '../state/session.svelte';

  // The sheet's audit lines as the audit file holds them, newest first; with a name in the filter,
  // only the lines about that person, followed (for a person transferred in) by the lines about them
  // from the sheet they came from, as that sheet's file holds them. Read from the file on each show: nothing is kept here.
  let filter = $state('');
  let lines = $state<string[]>([]);
  let error = $state('');
  // Each show replaces the one before: an answer to an older show is dropped.
  let request = 0;

  async function show(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    const mine = ++request;
    error = '';
    lines = [];
    const sheet = session.sheet;
    const name = filter.trim();
    try {
      const path =
        `/api/sheets/${encodeURIComponent(sheet)}/audit` + (name ? `?name=${encodeURIComponent(name)}` : '');
      const got = await getJson<string[]>(path);
      if (mine === request && session.sheet === sheet) lines = got;
    } catch {
      if (mine === request) error = 'Could not read the audit lines.';
    }
  }
</script>

<section data-testid="audit-viewer">
  <h2>Audit</h2>
  <form data-testid="audit-form" onsubmit={show}>
    <label>
      Person
      <input type="text" data-testid="audit-filter" bind:value={filter} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="audit-show">Show</button>
    {#if error}<p data-testid="audit-error" role="alert">{error}</p>{/if}
  </form>
  <ol data-testid="audit-lines">
    {#each lines as line, i (i)}
      <li data-testid="audit-line">{line}</li>
    {/each}
  </ol>
</section>
