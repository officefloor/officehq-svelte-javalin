<script lang="ts">
  import { getJson } from '../api/http';

  let { sheet }: { sheet: string } = $props();

  /** The policy version lines, oldest first: `<version> <from or start> <key>=<value> <claims>`. */
  let lines = $state<string[]>([]);
  let error = $state('');
  let showing = $state(false);

  async function show(): Promise<void> {
    error = '';
    lines = [];
    showing = true;
    try {
      lines = await getJson<string[]>(`/api/sheets/${encodeURIComponent(sheet)}/policy-versions`);
    } catch {
      error = 'The policy versions could not be read.';
    } finally {
      showing = false;
    }
  }
</script>

<section data-testid="policy-viewer">
  <h4>Policy versions</h4>
  <button type="button" data-testid="policy-show" disabled={showing} onclick={show}>Show</button>
  {#if error}<p data-testid="policy-error" role="alert">{error}</p>{/if}
  <ul data-testid="policy-list">
    {#each lines as line, i (i)}
      <li data-testid="policy-line">{line}</li>
    {/each}
  </ul>
</section>
