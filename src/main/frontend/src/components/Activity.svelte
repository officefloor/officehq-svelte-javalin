<script lang="ts">
  import { getJson } from '../api/http';
  import { session } from '../state/session.svelte';

  // The sheet's activity: for every user and every event in the sheet's audit file, one line
  // `<user> <EVENT> <count>`, sorted by user then event. Read from the file on each show.
  let lines = $state<string[]>([]);
  let error = $state('');
  // Each show replaces the one before: an answer to an older show is dropped.
  let request = 0;

  async function show(): Promise<void> {
    const mine = ++request;
    error = '';
    lines = [];
    const sheet = session.sheet;
    try {
      const got = await getJson<string[]>(`/api/sheets/${encodeURIComponent(sheet)}/activity`);
      if (mine === request && session.sheet === sheet) lines = got;
    } catch {
      if (mine === request) error = 'Could not read the activity.';
    }
  }
</script>

<section data-testid="activity">
  <h2>Activity</h2>
  <button type="button" data-testid="activity-show" onclick={show}>Show</button>
  {#if error}<p data-testid="activity-error" role="alert">{error}</p>{/if}
  <ol data-testid="activity-lines">
    {#each lines as line, i (i)}
      <li data-testid="activity-line">{line}</li>
    {/each}
  </ol>
</section>
