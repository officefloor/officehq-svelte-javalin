<script lang="ts">
  import { getJson } from '../api/http';
  import { session } from '../session.svelte';

  // The duplicate claims: per person, date and amount with two or more live claims; it records nothing.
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
      const list = await getJson<string[]>(`/api/sheets/${encodeURIComponent(sheet)}/duplicates`);
      if (mine === run && session.sheet === sheet) lines = list;
    } catch {
      if (mine === run) error = 'The duplicate claims could not be read.';
    }
  }
</script>

<section data-testid="dups">
  <h2>Duplicate claims</h2>
  <button type="button" data-testid="dups-show" onclick={show}>Show</button>
  {#if error}<p data-testid="dups-error" role="alert">{error}</p>{/if}
  <ul data-testid="dup-lines">
    {#each lines as line, i (i)}
      <li data-testid="dup-line">{line}</li>
    {/each}
  </ul>
</section>
