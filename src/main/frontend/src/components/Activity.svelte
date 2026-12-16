<script lang="ts">
  import { session } from '../session.svelte';
  import { getJson } from '../api/http';

  let lines = $state<string[]>([]);
  let error = $state('');
  let loading = $state(false);

  async function show(): Promise<void> {
    if (loading) return; // a second press before the first has answered
    error = '';
    lines = [];
    loading = true;
    try {
      const res = await getJson<{ lines: string[] }>(`/api/sheets/${encodeURIComponent(session.sheet)}/activity`);
      lines = res.lines;
    } catch {
      error = 'The activity could not be read.';
    } finally {
      loading = false;
    }
  }
</script>

<section data-testid="activity">
  <h2>Activity</h2>
  <button type="button" data-testid="activity-show" disabled={loading} onclick={show}>Show</button>
  {#if error}<p data-testid="activity-error">{error}</p>{/if}
  <ol>
    {#each lines as line, i (i)}
      <li data-testid="activity-line">{line}</li>
    {/each}
  </ol>
</section>
