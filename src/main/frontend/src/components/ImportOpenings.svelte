<script lang="ts">
  import { importOpenings } from '../state/periods.svelte';

  let text = $state('');
  let error = $state('');
  // How many lines the last paste put through; cleared while the next one runs.
  let done = $state<number | null>(null);
  // A paste waiting for its answer: another meanwhile is ignored, so it adds its balances once.
  let busy = false;

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (busy) return;
    error = '';
    done = null;
    if (!text.trim()) {
      error = 'Paste lines of name,period,amount.';
      return;
    }
    busy = true;
    try {
      done = await importOpenings(text);
      text = '';
    } catch {
      error = 'Could not paste the opening balances: check every line.';
    } finally {
      busy = false;
    }
  }
</script>

<form data-testid="opening-form" onsubmit={submit}>
  <label>
    Opening balances (name,period,amount — one per line)
    <textarea data-testid="opening-import" rows="3" bind:value={text} oninput={() => (error = '')}></textarea>
  </label>
  <button type="submit" data-testid="opening-import-submit">Paste openings</button>
  {#if done !== null}
    <span>Added <strong data-testid="opening-import-done">{done}</strong></span>
  {/if}
  {#if error}<p data-testid="opening-error" role="alert">{error}</p>{/if}
</form>
