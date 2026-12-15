<script lang="ts">
  import { getJson } from '../api/http';
  import { session } from '../session.svelte';

  // A claim's timeline: the audit lines about it, newest first, each as the file holds it. It records nothing.
  let { claimId }: { claimId: number } = $props();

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
      const list = await getJson<string[]>(
        `/api/sheets/${encodeURIComponent(sheet)}/claims/${claimId}/timeline`,
      );
      if (mine === run && session.sheet === sheet) lines = list;
    } catch {
      if (mine === run) error = 'The timeline could not be read.';
    }
  }
</script>

<button type="button" data-testid="claim-timeline" onclick={show}>Timeline</button>
{#if error}<p data-testid="claim-timeline-error" role="alert">{error}</p>{/if}
<ol data-testid="claim-timeline-lines">
  {#each lines as line, i (i)}
    <li data-testid="claim-timeline-line">{line}</li>
  {/each}
</ol>
