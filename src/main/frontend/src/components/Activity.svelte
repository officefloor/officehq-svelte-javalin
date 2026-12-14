<script lang="ts">
  import { getJson } from '../api/http';

  let { sheet }: { sheet: string } = $props();

  let lines = $state<string[]>([]);
  let error = $state('');
  let loading = $state(false);

  async function show(): Promise<void> {
    if (loading) return;
    error = '';
    lines = [];
    loading = true;
    try {
      lines = await getJson<string[]>(`/api/sheets/${encodeURIComponent(sheet)}/activity`);
    } catch {
      error = 'Could not read the activity.';
    } finally {
      loading = false;
    }
  }
</script>

<section data-testid="activity">
  <h3>Activity</h3>
  <button type="button" data-testid="activity-show" disabled={loading} onclick={show}>Show</button>
  {#if error}<p data-testid="activity-error" role="alert">{error}</p>{/if}
  <ol data-testid="activity-lines">
    {#each lines as line, i (i)}
      <li data-testid="activity-line">{line}</li>
    {/each}
  </ol>
</section>
