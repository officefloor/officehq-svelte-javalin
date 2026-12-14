<script lang="ts">
  import { getJson } from '../api/http';

  let { sheet }: { sheet: string } = $props();

  /** One line per user and event: `<user> <EVENT> <count>`, sorted by user then event. */
  let lines = $state<string[]>([]);
  let error = $state('');
  let showing = $state(false);

  async function show(): Promise<void> {
    error = '';
    lines = [];
    showing = true;
    try {
      lines = await getJson<string[]>(`/api/sheets/${encodeURIComponent(sheet)}/activity`);
    } catch {
      error = 'The activity could not be read.';
    } finally {
      showing = false;
    }
  }
</script>

<section data-testid="activity">
  <h4>Activity</h4>
  <button type="button" data-testid="activity-show" disabled={showing} onclick={show}>Show activity</button>
  {#if error}<p data-testid="activity-error" role="alert">{error}</p>{/if}
  <ul data-testid="activity-list">
    {#each lines as line, i (i)}
      <li data-testid="activity-line">{line}</li>
    {/each}
  </ul>
</section>
