<script lang="ts">
  import { listActivity } from '../api/audit';

  // The sheet's activity: per user and event, how many lines the audit file holds. It reads the
  // file each time it is shown; it keeps no record of its own.
  let { sheetId }: { sheetId: string } = $props();

  let lines = $state<string[]>([]);
  let error = $state('');
  let showing = $state(false);

  async function show(): Promise<void> {
    if (showing) return;
    error = '';
    lines = [];
    showing = true;
    try {
      lines = await listActivity(sheetId);
    } catch {
      error = 'Could not read the activity.';
    } finally {
      showing = false;
    }
  }
</script>

<section data-testid="activity">
  <h3>Activity</h3>
  <button type="button" data-testid="activity-show" disabled={showing} onclick={show}>Show</button>
  {#if error}
    <p role="alert" data-testid="activity-error">{error}</p>
  {/if}
  <ul>
    {#each lines as line, i (i)}
      <li data-testid="activity-line">{line}</li>
    {/each}
  </ul>
</section>
