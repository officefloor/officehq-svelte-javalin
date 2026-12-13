<script lang="ts">
  import { session } from '../session.svelte';
  import { getJson } from '../api/http';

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

  async function show(): Promise<void> {
    const mine = ++request;
    lines = [];
    viewError = '';
    try {
      const got = await getJson<string[]>(`/api/sheets/${encodeURIComponent(session.sheet)}/activity`);
      if (mine === request) lines = got;
    } catch {
      if (mine === request) viewError = 'Could not read the activity.';
    }
  }
</script>

<section data-testid="activity">
  <h2>Activity</h2>
  <button type="button" data-testid="activity-show" onclick={show}>Show activity</button>
  {#if viewError}<p data-testid="activity-error" role="alert">{viewError}</p>{/if}
  <ul data-testid="activity-lines">
    {#each lines as line, i (i)}
      <li data-testid="activity-line">{line}</li>
    {/each}
  </ul>
</section>
