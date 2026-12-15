<script lang="ts">
  import { getJson } from '../api/http';
  import { session } from '../session.svelte';

  // The sheet's activity: per user and event, how many lines the audit file holds; it records nothing.
  let lines = $state<string[]>([]);
  let error = $state('');
  let run = 0; // only the answer to the latest press is shown

  async function show(): Promise<void> {
    const sheet = session.sheet;
    if (!sheet) return;
    const mine = ++run;
    error = '';
    lines = [];
    try {
      const list = await getJson<string[]>(`/api/sheets/${encodeURIComponent(sheet)}/activity`);
      if (mine === run && session.sheet === sheet) lines = list;
    } catch {
      if (mine === run) error = 'The activity could not be read.';
    }
  }
</script>

<section data-testid="activity">
  <h2>Activity</h2>
  <button type="button" data-testid="activity-show" onclick={show}>Show</button>
  {#if error}<p data-testid="activity-error" role="alert">{error}</p>{/if}
  <ul data-testid="activity-lines">
    {#each lines as line, i (i)}
      <li data-testid="activity-line">{line}</li>
    {/each}
  </ul>
</section>
