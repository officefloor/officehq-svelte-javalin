<script lang="ts">
  import { session } from '../session.svelte';
  import { getJson } from '../api/http';

  let filter = $state('');
  let lines = $state<string[]>([]);
  let viewError = $state('');
  // Each press of show supersedes the one before; only the latest answer is shown.
  let request = 0;

  // Every load of a sheet (including re-loading the same one) clears the list shown.
  $effect(() => {
    void session.loadCount;
    void session.sheet;
    lines = [];
    viewError = '';
    request++;
  });

  async function show(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    const mine = ++request;
    lines = [];
    viewError = '';
    try {
      const name = filter.trim();
      const query = name ? `?name=${encodeURIComponent(name)}` : '';
      const got = await getJson<string[]>(`/api/sheets/${encodeURIComponent(session.sheet)}/audit${query}`);
      if (mine === request) lines = got;
    } catch {
      if (mine === request) viewError = 'Could not read the audit lines.';
    }
  }
</script>

<section data-testid="audit-viewer">
  <h2>Audit</h2>
  <form data-testid="audit-form" onsubmit={show} oninput={() => (viewError = '')}>
    <label>Person <input data-testid="audit-filter" bind:value={filter} /></label>
    <button type="submit" data-testid="audit-show">Show</button>
    {#if viewError}<p data-testid="audit-error" role="alert">{viewError}</p>{/if}
  </form>
  <ul data-testid="audit-lines">
    {#each lines as line, i (i)}
      <li data-testid="audit-line">{line}</li>
    {/each}
  </ul>
</section>
