<script lang="ts">
  import { fig } from '../locale.svelte';
  import { getJson } from '../api/http';

  // Duplicate claims: per person, each date and amount with two or more claims (VOID and DELETED
  // left out). Read from the server each time the button is pressed.
  let { sheetId, loaded }: { sheetId: string; loaded: number } = $props();

  type Duplicate = { personId: number; name: string; date: string; amount: string; count: number };
  let lines = $state<Duplicate[] | null>(null);
  let error = $state('');
  let ticket = 0;

  // A (re-)loaded sheet hides the lines until they are asked for again.
  $effect(() => {
    void loaded;
    void sheetId;
    ticket++;
    lines = null;
    error = '';
  });

  async function show(): Promise<void> {
    const mine = ++ticket;
    lines = null;
    error = '';
    try {
      const found = await getJson<Duplicate[]>(`/api/sheets/${encodeURIComponent(sheetId)}/duplicates`);
      if (mine === ticket) lines = found;
    } catch {
      if (mine === ticket) error = 'The duplicate claims could not be loaded.';
    }
  }
</script>

<section data-testid="dups">
  <h3>Duplicate claims</h3>
  <button type="button" data-testid="dups-show" onclick={show}>Show duplicates</button>
  {#if lines}
    {#if lines.length === 0}
      <p data-testid="dups-empty">No duplicate claims.</p>
    {:else}
      <ul>
        {#each lines as d (`${d.personId} ${d.date} ${d.amount}`)}
          <li data-testid="dup-line">{d.name} {d.date} {fig(d.amount)} x{d.count}</li>
        {/each}
      </ul>
    {/if}
  {/if}
  {#if error}<p data-testid="dups-error">{error}</p>{/if}
</section>
