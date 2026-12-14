<script lang="ts">
  import { getJson } from '../api/http';

  let { sheet }: { sheet: string } = $props();

  /** One line per person, date and amount with two or more claims: `<name> <date> <amount> x<count>`. */
  let lines = $state<string[]>([]);
  let error = $state('');
  let showing = $state(false);

  async function show(): Promise<void> {
    error = '';
    lines = [];
    showing = true;
    try {
      lines = await getJson<string[]>(`/api/sheets/${encodeURIComponent(sheet)}/duplicate-claims`);
    } catch {
      error = 'The duplicate claims could not be read.';
    } finally {
      showing = false;
    }
  }
</script>

<section data-testid="dups">
  <h4>Duplicate claims</h4>
  <button type="button" data-testid="dups-show" disabled={showing} onclick={show}>Show duplicate claims</button>
  {#if error}<p data-testid="dups-error" role="alert">{error}</p>{/if}
  <ul data-testid="dups-list">
    {#each lines as line, i (i)}
      <li data-testid="dup-line">{line}</li>
    {/each}
  </ul>
</section>
