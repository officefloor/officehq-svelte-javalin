<script lang="ts">
  import { getJson } from '../api/http';

  let { sheet }: { sheet: string } = $props();

  let lines = $state<string[]>([]);
  let error = $state('');
  let showing = $state(false);

  // Reads the sheet's audit file as it stands now: how many records of each event each user wrote.
  async function show(): Promise<void> {
    if (showing) return; // a second press before the first has answered
    error = '';
    lines = [];
    showing = true;
    try {
      const res = await getJson<{ lines: string[] }>(`/api/sheets/${encodeURIComponent(sheet)}/activity`);
      lines = res.lines;
    } catch (e) {
      error = (e as Error).message;
    } finally {
      showing = false;
    }
  }
</script>

<section>
  <h2>Activity</h2>
  <button type="button" data-testid="activity-show" disabled={showing} onclick={show}>Show</button>
  {#if error}<p role="alert" data-testid="activity-error">{error}</p>{/if}
  <ul>
    {#each lines as line, i (i)}
      <li data-testid="activity-line">{line}</li>
    {/each}
  </ul>
</section>
