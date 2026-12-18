<script lang="ts">
  import { getJson } from '../api/http';

  // The sheet's activity: for every user and every event in its audit file, one line
  // "<user> <EVENT> <count>", sorted by user then event. It reads the file afresh on each press.
  let { sheetId, loaded }: { sheetId: string; loaded: number } = $props();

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

  async function show(): Promise<void> {
    const mine = ++ticket;
    lines = [];
    error = '';
    try {
      const list = await getJson<string[]>(`/api/sheets/${encodeURIComponent(sheetId)}/activity`);
      if (mine === ticket) lines = list;
    } catch {
      if (mine === ticket) error = 'The activity could not be read.';
    }
  }
</script>

<section data-testid="activity">
  <h3>Activity</h3>
  <button type="button" data-testid="activity-show" onclick={show}>Show</button>
  {#if error}<p data-testid="activity-error">{error}</p>{/if}
  <ol data-testid="activity-lines">
    {#each lines as line, i (i)}
      <li data-testid="activity-line">{line}</li>
    {/each}
  </ol>
</section>
